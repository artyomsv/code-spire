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
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.HeldPublish;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeType;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import org.eclipse.microprofile.reactive.messaging.Message;

/**
 * The two work consumers on real stores and a fake runtime whose checks stay until they are removed. Every row it makes
 * names a TEST run.
 */
final class HeldBuildFixture {
    static final String HEAD = "b".repeat(40);
    static final String PUSHED = "{\"event\":\"pushed\",\"ref\":\"refs/heads/spire/TEST-build\"}";

    final WorkRunStore runs;
    final List<String> ids = new CopyOnWriteArrayList<>();
    /** What happened, in order: a check's start and end in the runtime, a launch, a publication. */
    final List<String> events = new CopyOnWriteArrayList<>();
    final List<RunResult> reported = new CopyOnWriteArrayList<>();
    final Map<UUID, RunVerification.RunWorkVerified> checked = new ConcurrentHashMap<>();
    final Runtime runtime = new Runtime();
    final WorkVerifyWorker checks = new WorkVerifyWorker();
    final WorkRunWorker builds = new WorkRunWorker();
    /** When set, a check that has claimed waits here, before it has made anything. */
    volatile CountDownLatch beforeTheFirstObject = new CountDownLatch(0);
    /** When set, no link to a build in a store can be made. */
    volatile RuntimeException linkFailure;
    final CountDownLatch checkClaimed = new CountDownLatch(1);

    HeldBuildFixture(WorkRunStore runs, WorkVerifyStore verifies, HeldBuildUsers users) {
        this.runs = runs;
        checks.buildLane = BuildLaneTest.lane("on");
        checks.store = verifies;
        checks.runs = runs;
        checks.runtime = runtime;
        checks.registry = new RunRegistry();
        checks.users = users;
        checks.stored = new FakeStoredBuilds();
        builds.stored = checks.stored;
        builds.declined = new FakeDeclinedPermits();
        checks.successors = successors();
        checks.reporter = checkReporter();
        builds.store = runs;
        builds.runtime = runtime;
        builds.users = users;
        builds.successors = checks.successors;
        builds.registry = checks.registry;
        builds.failures = new FakeRunFailures();
        builds.launcher = launcher();
        builds.staleAfterSeconds = 60;
        builds.results = buildReporter();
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

    /** Its checks run until they are removed, as a pod does; one that {@code passes} names ends at once. */
    final class Runtime extends RunLauncherTest.FakeRuntime implements PublicationRuntime {
        final Map<UUID, CountDownLatch> live = new ConcurrentHashMap<>();
        final Set<UUID> passes = ConcurrentHashMap.newKeySet();
        final List<UUID> removals = new CopyOnWriteArrayList<>();
        volatile boolean removalFails;
        /** Runs inside each removal, before it takes effect. */
        volatile Consumer<UUID> duringRemoval = attempt -> { };
        /** Runs while the publisher of a permit works. */
        volatile Runnable duringPublication = () -> { };
        /** The last line of the publisher, which is told whether a new one may start. */
        volatile Function<Boolean, String> publisher = mayStart -> PUSHED;
        /** Runs when a permit is taken back. An arm that cannot do it has none. */
        volatile Consumer<UUID> takesBack;
        /** Runs while the kept work of a build is removed. */
        volatile Runnable duringDestroy = () -> { };
        /** Whether this arm keeps a unit, and the mark of a publication on it, for a build that a store has. */
        volatile boolean isUnitKept = true;
        volatile boolean isListed = true;
        volatile boolean isWhole = true;
        volatile boolean isPublisherGone;
        /** What the worker answered when a publisher was about to start. */
        final List<Boolean> marks = new CopyOnWriteArrayList<>();
        /** Whether a publisher that is not here might be made. */
        final List<Boolean> mayBeMade = new CopyOnWriteArrayList<>();
        /** Runs when the arm is asked for the hold of a listed unit. */
        volatile Runnable beforeTheHold = () -> { };
        /** What a check that did not pass exits with: the code of a kill, as on Docker for a removed container. */
        volatile int exitCode = 137;

        /** The arm that the test profile's stores write on a build. */
        @Override public RuntimeType type() { return RuntimeType.DOCKER; }

        @Override public List<RunHandle> discoverUnits() {
            return isListed ? ids.stream().map(id -> new RunHandle(id, "TEST-unit")).toList() : List.of();
        }

        @Override public boolean unitOutlivesItsWork() { return isUnitKept; }
        @Override public boolean isWholeOnDisk(RunHandle run) { return isWhole; }
        @Override public boolean publisherGone(RunHandle run, UUID permit) { return isPublisherGone; }

        /** Marks as an arm does that keeps no mark of its own: only a publisher that it starts. */
        @Override public Finalization publishHeld(RunHandle run, HeldPublish publish) {
            BooleanSupplier allowed = publish.start().allowed();
            if (!isUnitKept) {
                mayBeMade.add(publish.start().mayBeMade().getAsBoolean());
                if (allowed.getAsBoolean()) {
                    marks.add(publish.start().marked().getAsBoolean());
                }
            }
            return publishHeld(run, publish.binding(), publish.permitId(), publish.publication(), publish.lines(), allowed);
        }

        @Override public VerifyRun verifyHeld(RunHandle run, PublicationKey key, VerifyUnitSpec spec, BooleanSupplier mayContinue) {
            if (passes.contains(spec.attemptId())) {
                return new VerifyRun(HEAD, VerifyRun.Prepare.PREPARED, List.of(new VerifyRun.Check(0, 5, List.of())), false);
            }
            CountDownLatch check = live.get(spec.attemptId());
            if (check != null) { // Null when it was removed before it could wait.
                HeldBuildFixture.await(check);
            }
            return new VerifyRun(HEAD, VerifyRun.Prepare.PREPARED, List.of(new VerifyRun.Check(exitCode, 5, List.of())), false);
        }

        @Override public void removeVerify(RunHandle run, UUID attempt) {
            removals.add(attempt);
            duringRemoval.accept(attempt);
            if (removalFails) {
                throw new IllegalStateException("TEST daemon refused");
            }
            CountDownLatch check = live.remove(attempt);
            if (check != null) {
                events.add("check removed");
                check.countDown();
            }
        }

        @Override public RunHandle createHeld(RunUnitSpec spec, PublicationKey key) {
            throw new AssertionError("the fake launcher creates no unit");
        }

        volatile boolean isHeld = true;

        @Override public boolean publicationHeld(RunHandle run) {
            beforeTheHold.run();
            return isHeld;
        }

        @Override public Finalization publishHeld(RunHandle run, PublicationKey key, UUID permit, RunUnitSpec spec,
                Consumer<String> lines, BooleanSupplier mayStart) {
            events.add("published with " + live.size() + " checks");
            duringPublication.run();
            String said = publisher.apply(mayStart.getAsBoolean());
            said.lines().forEach(lines);
            boolean isStarted = !said.contains("PUBLICATION_CANCELLED");
            return isStarted ? Finalization.salvaged(0, "TEST exited") : Finalization.faulted("TEST not started");
        }

        @Override public boolean takesBackPermits() { return takesBack != null; }
        @Override public void takeBackPermit(RunHandle run, PublicationKey key, UUID permit) { takesBack.accept(permit); }

        @Override public void destroyHeld(RunHandle run, PublicationKey key) {
            events.add("destroyed with " + live.size() + " checks");
            duringDestroy.run();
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
