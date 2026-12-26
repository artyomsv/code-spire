package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkPublicationPermit;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.VerifyUnitSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.eclipse.microprofile.reactive.messaging.Message;

/**
 * The two work consumers on real stores and a fake runtime whose checks stay until they are removed. Every row it makes
 * names a TEST run.
 */
final class HeldBuildFixture {
    static final String HEAD = "b".repeat(40);
    static final String PUSHED = "{\"event\":\"pushed\",\"ref\":\"refs/heads/spire/TEST-build\"}";

    final WorkRunStore runs;
    final List<String> ids;
    /** What happened, in order: a check's start and end in the runtime, a launch, a publication. */
    final List<String> events;
    final List<RunResult> reported = new CopyOnWriteArrayList<>();
    final Map<UUID, RunVerification.RunWorkVerified> checked = new ConcurrentHashMap<>();
    final HeldBuildArm runtime;
    final WorkVerifyWorker checks = new WorkVerifyWorker();
    final WorkRunWorker builds = new WorkRunWorker();
    /** When set, a check that has claimed waits here, before it has made anything. */
    volatile CountDownLatch beforeTheFirstObject = new CountDownLatch(0);
    /** When set, no link to a build in a store can be made. */
    volatile RuntimeException linkFailure;
    final CountDownLatch checkClaimed = new CountDownLatch(1);

    HeldBuildFixture(WorkRunStore runs, WorkVerifyStore verifies, HeldBuildUsers users) {
        this(runs, verifies, new HeldBuildArm(new CopyOnWriteArrayList<>(), new CopyOnWriteArrayList<>()));
        uses(users);
    }

    /** A worker beside another one: both see the units of the same arm, and what happens there. */
    HeldBuildFixture(WorkRunStore runs, WorkVerifyStore verifies, HeldBuildArm arm) {
        this.runs = runs;
        runtime = arm;
        ids = arm.ids;
        events = arm.events;
        checks.buildLane = BuildLaneTest.lane("on");
        checks.store = verifies;
        checks.runs = runs;
        checks.runtime = runtime;
        checks.registry = new RunRegistry();
        checks.failures = new FakeRunFailures();
        checks.stored = new FakeStoredBuilds();
        builds.hand = new WorkInHand();
        checks.hand = builds.hand;
        builds.stored = checks.stored;
        builds.declined = new FakeDeclinedPermits();
        builds.elsewhere = new NothingElsewhere();
        checks.successors = successors();
        checks.reporter = checkReporter();
        builds.store = runs;
        builds.runtime = runtime;
        builds.host = TestHosts.of(runtime, TestHosts.APPLICATION);
        builds.successors = checks.successors;
        builds.registry = checks.registry;
        builds.failures = checks.failures;
        builds.launcher = launcher();
        builds.staleAfterSeconds = 60;
        builds.liveness = HeartbeatLivenessTest.steady();
        builds.handBacks.pause = wait -> { };
        builds.deadline = new StopDeadline();
        builds.deadline.budget = Duration.ofSeconds(30);
        builds.results = buildReporter();
    }

    void uses(HeldBuildUsers users) {
        checks.users = users;
        builds.users = users;
    }

    private RunVerificationReporter checkReporter() {
        return new RunVerificationReporter() {
            @Override public boolean report(RunVerification result) {
                if (result instanceof RunVerification.RunWorkVerified verified) {
                    checked.put(verified.verification().attemptId(), verified);
                }
                return true;
            }
        };
    }

    private RunResultReporter buildReporter() {
        return new RunResultReporter() {
            @Override public boolean report(RunResult result) {
                reported.add(result);
                return true;
            }

            @Override public void post(RunResult result) {
                report(result);
            }
        };
    }

    private RunLauncher launcher() {
        return new RunLauncher() {
            @Override public RunResult launchHeld(RunCommand.ExecuteWorkRun build, RunObserver observer,
                    Consumer<RunUnitSpec> saved) {
                saved.accept(unit(build.runId()));
                events.add("launched with " + HeldBuildFixture.this.runtime.live.size() + " checks");
                return ready(build);
            }
        };
    }

    private HeldUnitSuccessors successors() {
        return new HeldUnitSuccessors() {
            @Override public VerifyUnitSpec verifyUnit(RunCommand.ExecuteWorkRun held, RunCommand.VerifyWork command) {
                checkClaimed.countDown();
                HeldBuildFixture.await(beforeTheFirstObject);
                // Said before it is live: whoever sees it live may remove it at once.
                events.add("check started");
                runtime.live.put(command.attemptId(), new CountDownLatch(1));
                return verifyUnitOf(command);
            }

            @Override public RunUnitSpec publication(RunUnitSpec held, RunCommand.ExecuteWorkRun original,
                    RunCommand.PublishWorkRun request) {
                if (linkFailure != null) {
                    throw linkFailure;
                }
                return held;
            }

            @Override RunUnitSpec withoutItsBuild(RunUnitSpec held, RunCommand.ExecuteWorkRun original,
                    RunCommand.PublishWorkRun request) {
                return held;
            }
        };
    }

    /** Only its attempt is read by the fake runtime; the rest is what a verify unit must have. */
    static VerifyUnitSpec verifyUnitOf(RunCommand.VerifyWork command) {
        Mount tree = Mount.writable(VerifyUnitSpec.VOLUME_PREFIX + command.attemptId(), VerifyUnitSpec.WORKSPACE_PATH);
        ContainerSpec prepare = new ContainerSpec("TEST-image", List.of("TEST-prepare"), Map.of(),
                List.of(Mount.readOnly(VerifyUnitSpec.HANDOFF, "/handoff"), tree));
        return new VerifyUnitSpec(command.runId(), command.attemptId(), prepare, List.of(), EnterpriseEnvironment.NONE,
                64L << 20, 500_000_000L, 16L << 20, Duration.ofSeconds(60));
    }

    static void await(CountDownLatch latch) {
        try {
            org.junit.jupiter.api.Assertions.assertTrue(latch.await(30, TimeUnit.SECONDS), "TEST waited 30 s in vain");
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        }
    }

    /** A build that reached its checkpoint and waits. */
    RunCommand.ExecuteWorkRun waiting() {
        RunCommand.ExecuteWorkRun build = command();
        runs.claim(build);
        becomesReady(build);
        return build;
    }

    void becomesReady(RunCommand.ExecuteWorkRun build) {
        runs.saveUnit(build.runId(), unit(build.runId()));
        runs.buildResult(ready(build));
    }

    RunCommand.ExecuteWorkRun command() {
        String id = "TEST-held-users-" + UUID.randomUUID();
        ids.add(id);
        RunCommand.ExecuteRun execution = new RunCommand.ExecuteRun(id, new RepoRef("TEST-workspace", "TEST-repo"),
                "https://example.invalid/TEST/repo.git", "main", "a".repeat(40), "spire/TEST-build", "TEST-prompt",
                "TEST-harness", "TEST-model", "TEST-agent-image", List.of(), 60, "TEST-scm-ciphertext",
                "TEST-harness-ciphertext");
        return new RunCommand.ExecuteWorkRun(execution,
                new WorkRunBinding("TEST-item", 1, UUID.randomUUID(), "a".repeat(64)));
    }

    RunCommand.ExecuteWorkRun retryOf(RunCommand.ExecuteWorkRun held) {
        RunCommand.ExecuteWorkRun build = command();
        return new RunCommand.ExecuteWorkRun(build.execution().fromCheckpoint(held.runId(), HEAD), build.work());
    }

    static RunCommand.VerifyWork checkOf(RunCommand.ExecuteWorkRun held) {
        return new RunCommand.VerifyWork(held.runId(), held.work(), UUID.randomUUID(), HEAD, List.of("TEST-check"), 60);
    }

    static RunCommand.PublishWorkRun permitOf(RunCommand.ExecuteWorkRun held) {
        return permitOf(held, HEAD, Instant.now().plusSeconds(60));
    }

    static RunCommand.PublishWorkRun permitOf(RunCommand.ExecuteWorkRun held, String head, Instant expires) {
        return new RunCommand.PublishWorkRun(held.runId(), new WorkPublicationPermit(held.work(), UUID.randomUUID(), head,
                Instant.now().minusSeconds(60), expires, List.of()), "TEST-scm-ciphertext");
    }

    static RunResult.RunWorkReady ready(RunCommand.ExecuteWorkRun build) {
        return new RunResult.RunWorkReady(build.runId(), build.work(), HEAD, List.of("TEST-file"), Map.of("INPUT", 7L), 12);
    }

    static RunUnitSpec unit(String id) {
        ContainerSpec part = new ContainerSpec("TEST-image", List.of("TEST-command"), Map.of(), List.of());
        return new RunUnitSpec(id, part, part, part, EnterpriseEnvironment.NONE, EgressPolicy.OFF, 64L << 20,
                500_000_000L, 16L << 20, Duration.ofSeconds(60));
    }

    void check(RunCommand.VerifyWork command) {
        checks.execute(message(command), command).toCompletableFuture().join();
    }

    void build(RunCommand.ExecuteWorkRun command) {
        builds.execute(message(command), command).toCompletableFuture().join();
    }

    private static Message<RunCommand> message(RunCommand command) {
        return Message.of(command, () -> CompletableFuture.completedFuture(null));
    }

    String reasonOf(RunCommand.VerifyWork command) {
        return checked.get(command.attemptId()).verification().reason();
    }
}
