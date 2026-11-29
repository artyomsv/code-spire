package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkArtifact;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeCapabilities;
import dev.codespire.runtime.RuntimeType;
import io.smallrye.reactive.messaging.kafka.Record;
import java.time.Duration;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The dispatcher's wiring, with the claim store, the launcher and the broker faked.
 *
 * <p>Written after a review found this class had no test at all — and the class had just shipped a
 * compile break to a shared tree. Its contract is order: claim, then ack, then run; and a
 * redelivery is dropped by the claim and never by the launcher. Each of those is a line that could
 * be swapped or deleted with every other test still green, so each has a test here that fails when
 * it is.
 */
class RunDispatcherTest {

    private static final RunCommand.ExecuteRun EXECUTE = new RunCommand.ExecuteRun(
            "run::github:acme/app:finding-1:1", new RepoRef("acme", "app"),
            "https://github.com/acme/app.git", "main", "abc1234", "spire/finding-1",
            "fix the typo", "codex", "gpt-5.6", "img", List.of(), 60, "enc-scm", "enc-harness");

    private static final RunResult.RunFinished FINISHED = new RunResult.RunFinished(
            EXECUTE.runId(), "refs/heads/spire/finding-1", List.of("a.txt"), List.of(), null, false, List.of());

    /**
     * In-memory claims: the first claim of a slot wins, exactly as the unique key does.
     *
     * <p>Every method the dispatcher reaches is overridden here, and nothing else.
     *
     * <p>{@code taken} was NOT overridden when the dispatcher started calling it, and the
     * inherited one opens a real {@code DataSource} — the seventh instance of this trap in this
     * milestone, and the first silent one sat under a catch. So {@code release} throws rather
     * than quietly doing nothing: a future path that calls it must come here and decide, instead
     * of getting a no-op that looks like coverage.
     */
    static final class FakeClaims extends RunClaimStore {
        final Set<String> taken = new HashSet<>();
        final List<String> order;

        FakeClaims(List<String> order) {
            this.order = order;
        }

        @Override
        public boolean claim(String runId, String slot) {
            order.add("claim");
            return taken.add(runId + "/" + slot);
        }

        /** Set to make the read fail, for the path where the claim table is unreadable. */
        RuntimeException readFailsWith;

        /**
         * Written by the next {@code taken} call, once, to stand in for a cancel that arrives
         * WHILE {@code create} is blocked. Nothing else can express that ordering: the claim has
         * to appear between the dispatcher's two reads.
         */
        String appearAfterFirstRead;

        @Override
        public boolean taken(String runId, String slot) {
            order.add("read-" + slot);
            if (readFailsWith != null) {
                throw readFailsWith;
            }
            boolean present = taken.contains(runId + "/" + slot);
            if (appearAfterFirstRead != null) {
                taken.add(appearAfterFirstRead);
                appearAfterFirstRead = null;
            }
            return present;
        }

        @Override
        public void release(String runId, String slot) {
            throw new UnsupportedOperationException(
                    "the dispatcher does not release claims; if that changed, decide what this "
                            + "fake should record rather than inheriting a database call");
        }
    }

    static final class FakeLauncher extends RunLauncher {
        final List<String> order;
        int launches;
        RuntimeException failWith;

        FakeLauncher(List<String> order) {
            this.order = order;
        }

        /** What the unit id would be, announced the way the real launcher announces it. */
        String unitId = "container-abc123";

        RunResult result = FINISHED;

        // The form the dispatcher actually calls. Overriding a different arity compiles, runs
        // the REAL launcher, and every assertion about ordering and idempotency then measures
        // nothing -- which is exactly what happened once on this class.
        /** Whether the fake reports the sandbox destroyed. Silence means it is still there. */
        boolean releasesTheUnit = true;

        /** Runs while the launcher is "executing", so a test can cancel a run in flight. */
        Runnable onLaunch;

        @Override
        public RunResult launch(RunCommand.ExecuteRun command, RunObserver observer) {
            order.add("launch");
            launches++;

            if (failWith != null) {
                throw failWith;
            }
            if (unitId != null) {
                observer.unitCreated(unitId, RunNotes.IGNORING);
            }
            // AFTER the unit exists, because that is the only window in which a real cancel can
            // reach a run: the registry has nothing to cancel before the sandbox is registered.
            if (onLaunch != null) {
                onLaunch.run();
            }
            if (releasesTheUnit) {
                observer.unitReleased();
            }
            return result;
        }

        /** Specification and plan runs (M4 slice 3), counted apart so a test sees which path ran. */
        int readOnlyLaunches;

        @Override
        public RunResult launchReadOnly(RunCommand.ExecuteWorkDraftRun draft, RunObserver observer) {
            order.add("launch-read-only");
            readOnlyLaunches++;
            observer.unitCreated(unitId, RunNotes.IGNORING);
            observer.unitReleased();
            return new RunWorkArtifact(draft.runId(), draft.draft(), "TEST-specification", false, null, 1, List.of());
        }

        /** Harness review runs (harness reviews, step 4), counted apart so a test sees which lane launched. */
        int reviewLaunches;

        /** What a review run reports; null means an answer built from the command. */
        RunResult reviewResult;

        @Override
        public RunResult launchReview(RunCommand.ExecuteReviewRun review, RunObserver observer) {
            order.add("launch-review");
            reviewLaunches++;
            observer.unitCreated(unitId, RunNotes.IGNORING);
            if (onLaunch != null) {
                onLaunch.run();
            }
            observer.unitReleased();
            return reviewResult != null ? reviewResult : new dev.codespire.contract.event.RunReviewArtifact(
                    review.runId(), review.review(), "TEST-findings", false, null, 1, List.of());
        }
    }

    static final class FakeEmitter implements Emitter<Record<String, RunResult>> {
        final List<RunResult> sent = new ArrayList<>();
        /** The broker refusing the full result — a record too large — while accepting a compact one. */
        boolean refuseFinished;
        /** The broker refusing everything: the run must still not be dead-lettered. */
        boolean refuseAll;

        @Override
        public CompletionStage<Void> send(Record<String, RunResult> record) {
            if (refuseAll || refuseFinished && record.value() instanceof RunResult.RunFinished) {
                return CompletableFuture.failedFuture(new IllegalStateException("record too large"));
            }
            sent.add(record.value());
            return CompletableFuture.completedFuture(null);
        }

        @Override
        public <M extends Message<? extends Record<String, RunResult>>> void send(M message) {
            sent.add(message.getPayload().value());
        }

        @Override
        public void complete() {
        }

        @Override
        public void error(Exception e) {
        }

        @Override
        public boolean isCancelled() {
            return false;
        }

        @Override
        public boolean hasRequests() {
            return true;
        }
    }

    /** A message that records whether, and in which order, it was acked or nacked. */
    static final class Delivery {
        final List<String> order;
        boolean acked;
        Throwable nacked;

        Delivery(List<String> order) {
            this.order = order;
        }

        Message<RunCommand> of(RunCommand payload) {
            return Message.of(payload,
                    () -> {
                        order.add("ack");
                        acked = true;
                        return CompletableFuture.completedFuture(null);
                    },
                    reason -> {
                        order.add("nack");
                        nacked = reason;
                        return CompletableFuture.completedFuture(null);
                    });
        }
    }

    private final List<String> order = new ArrayList<>();
    private final FakeClaims claims = new FakeClaims(order);
    private final FakeLauncher launcher = new FakeLauncher(order);

    /**
     * Records the one runtime call the dispatcher is allowed to make, and refuses the rest.
     *
     * <p>Placement, salvage and teardown belong to the launcher. The dispatcher reaches the
     * runtime for exactly one reason — stopping a unit cancelled while it was being created — so
     * every other method throws rather than offering a no-op that would look like coverage.
     */
    static final class FakeRuntime implements RunRuntime {
        final List<RunHandle> cancelled = new ArrayList<>();

        /** What the arm says about the build lane; empty, as on Docker, unless a test says otherwise. */
        java.util.Optional<String> buildLaneRefusal = java.util.Optional.empty();

        @Override
        public java.util.Optional<String> buildLaneRefusal() {
            return buildLaneRefusal;
        }

        @Override
        public void cancel(RunHandle handle) {
            cancelled.add(handle);
        }

        @Override
        public RuntimeType type() {
            return RuntimeType.DOCKER;
        }

        @Override
        public RuntimeCapabilities capabilities() {
            return new RuntimeCapabilities(false, true, false, true, true, false);
        }

        @Override
        public RunHandle create(RunUnitSpec spec) {
            throw new UnsupportedOperationException("the launcher creates units, not the dispatcher");
        }

        @Override
        public void attach(RunHandle handle, LogChannel channel, java.util.function.Consumer<String> lines) {
            throw new UnsupportedOperationException("the launcher reads logs, not the dispatcher");
        }

        @Override
        public void steer(RunHandle handle, String instruction) {
            throw new UnsupportedOperationException("steering rides the control listener");
        }

        @Override
        public Finalization salvage(RunHandle handle) {
            throw new UnsupportedOperationException("the launcher salvages, not the dispatcher");
        }

        @Override
        public void destroy(RunHandle handle) {
            throw new UnsupportedOperationException("cancel is not delete");
        }

        @Override
        public List<RunHandle> discoverUnits() {
            throw new UnsupportedOperationException("discovery is the watchdog's");
        }

        @Override
        public Duration drainWindow() {
            throw new UnsupportedOperationException("the ack budget reads this, not the dispatcher");
        }
    }

    private final FakeRuntime runtime = new FakeRuntime();
    private final FakeEmitter results = new FakeEmitter();
    private final FakeLeases leases = new FakeLeases(order);
    private final RunRegistry registry = new RunRegistry();
    private final RunDispatcher dispatcher = dispatcher();

    /**
     * Records the lease calls in the same order list as the claim and the launch, so the
     * take-before-create ordering is a fact about the sequence rather than about two separate
     * assertions that could both hold in the wrong order.
     *
     * <p>Every method the dispatcher reaches is overridden deliberately. An un-overridden one
     * opens a real database connection from a plain unit test -- a trap this repository has hit
     * four times in one milestone.
     */
    static final class FakeLeases extends WorkspaceLeases {
        final List<String> order;
        String unitId;
        boolean released;

        FakeLeases(List<String> order) {
            this.order = order;
        }

        /** false makes the dispatcher refuse, which is the one lease write that reports. */
        boolean takeSucceeds = true;

        boolean preserved;

        @Override
        public boolean take(String runId) {
            order.add("lease");
            return takeSucceeds;
        }

        @Override
        public void preserve(String runId) {
            order.add("preserve");
            preserved = true;
        }

        @Override
        public void recordUnit(String runId, String unit) {
            order.add("unit");
            unitId = unit;
        }

        @Override
        public void release(String runId) {
            order.add("release");
            released = true;
        }
    }

    private RunDispatcher dispatcher() {
        RunDispatcher d = new RunDispatcher();
        d.claims = claims;
        d.runtime = runtime;
        d.launcher = launcher;
        d.results = results;
        d.leases = leases;
        d.registry = registry;
        // The real collaborator with a faked credential source, so the dispatcher's own failures
        // get the same scrub and the same retry answer the launcher's do. Leaving it unwired is
        // what the review found: this class built details the launcher's rules never touched.
        d.failures = RunLauncherTest.failuresWith(new Credentials() {
            @Override
            public Scm scm(String runId, String packed) {
                return new Scm(RunLauncherTest.SCM_USERNAME, RunLauncherTest.READ_SECRET,
                        RunLauncherTest.SCM_USERNAME, RunLauncherTest.WRITE_SECRET);
            }

            @Override
            public java.util.Map<String, String> harnessEnv(String runId, String packed) {
                return java.util.Map.of("OPENAI_API_KEY", RunLauncherTest.MODEL_KEY);
            }
        });
        return d;
    }

    /**
     * M5: a runtime that serves review runs only refuses a build before any lease or unit, as BAD_COMMAND with its own
     * detail. The claim is still written, so a redelivery of the same command runs nothing either.
     */
    @Test
    void aBuildLaneCommandOnAnArmThatRefusesItFailsBadCommandBeforeAnyUnit() {
        runtime.buildLaneRefusal = java.util.Optional.of("TEST-refusal");

        Delivery delivery = new Delivery(order);
        dispatcher.onCommand(delivery.of(EXECUTE)).toCompletableFuture().join();

        assertTrue(delivery.acked);
        assertEquals(List.of("claim", "ack"), order, "no cancel read, no lease, no launch");
        assertEquals(0, launcher.launches);
        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, results.sent.getFirst());
        assertEquals(1, results.sent.size());
        assertEquals("BAD_COMMAND", failed.cause());
        assertEquals("TEST-refusal", failed.detail());
        assertFalse(failed.retryable());
        assertTrue(claims.taken.contains(EXECUTE.runId() + "/" + RunDispatcher.EXECUTE_SLOT));

        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();
        assertEquals(1, results.sent.size(), "a redelivery is dropped by the claim");
        assertEquals(0, launcher.launches);
    }
    @Test
    void claimsThenAcksThenRuns() {
        Delivery delivery = new Delivery(order);
        dispatcher.onCommand(delivery.of(EXECUTE)).toCompletableFuture().join();

        assertEquals(List.of("claim", "ack", "read-cancel", "lease", "launch", "unit", "read-cancel",
                        "release"), order,
                "the claim goes first (a crash between them must not lose the command), the ack "
                        + "before the run (an hour-long run must not age the record), the CANCEL "
                        + "check before anything is created -- a run stopped while its record was "
                        + "still on the topic must not get a sandbox, a lease or a credential -- "
                        + "then the LEASE before the unit can exist (a crash there leaves a row the "
                        + "watchdog can reconcile, where the reverse leaves a sandbox nothing knows "
                        + "about), and the cancel read AGAIN once the unit is registered. TWO reads "
                        + "is the whole fix: create() blocks on a pull and a clone, so a cancel "
                        + "arriving between them found an empty registry, wrote its claim, and "
                        + "nothing looked at it a second time. Deleting either read reopens a "
                        + "window, so both positions are pinned here rather than only the first.");
        assertTrue(delivery.acked);
        assertEquals(List.of("RunStarted", "RunFinished"),
                results.sent.stream().map(r -> r.getClass().getSimpleName()).toList());
    }

    private static final java.util.UUID DRAFT_ATTEMPT = java.util.UUID.fromString("00000000-0000-4000-8000-000000000004");

    private static final RunCommand.ExecuteWorkDraftRun DRAFT = new RunCommand.ExecuteWorkDraftRun(
            "run::github:acme/app:TEST-draft:1",
            new RunCommand.ExecuteRun("run::github:acme/app:TEST-draft:1", new RepoRef("acme", "app"),
                    "https://forge.example.test/acme/app.git", "main", "b".repeat(40), "spire/draft-" + DRAFT_ATTEMPT,
                    "TEST-write the specification", "codex", "gpt-5.6", "img", List.of(), 60, "enc-scm", "enc-harness"),
            new dev.codespire.contract.work.WorkDraftBinding("TEST-item", 1, DRAFT_ATTEMPT,
                    dev.codespire.contract.work.WorkDraftBinding.Kind.SPEC, "d".repeat(64)));

    /** A specification or plan run (M4 slice 3) takes the execute claim like any run, and launches read-only. */
    @Test
    void aDraftRunIsClaimedOnceAndLaunchedReadOnly() {
        dispatcher.onCommand(new Delivery(order).of(DRAFT)).toCompletableFuture().join();
        Delivery again = new Delivery(order);
        dispatcher.onCommand(again.of(DRAFT)).toCompletableFuture().join();

        assertEquals(1, launcher.readOnlyLaunches, "a redelivered draft must not spend twice");
        assertEquals(0, launcher.launches, "a draft run must never take the pushing path");
        assertTrue(again.acked);
        assertEquals(List.of("RunStarted", "RunWorkArtifact"),
                results.sent.stream().map(r -> r.getClass().getSimpleName()).toList());
        assertTrue(leases.released, "its unit is gone, so its lease is released");
    }

    /**
     * The held store is what {@code WorkRunWorker.recover} reads (A1): a draft run must never be put there, or
     * recovery would treat a destroyed read-only unit as a build awaiting publication.
     */
    @Test
    void recoverNeverSeesADraftRun() {
        int[] heldExecutions = {0};
        dispatcher.workRuns = new WorkRunWorker() {
            @Override
            public CompletionStage<Void> execute(Message<RunCommand> message, RunCommand.ExecuteWorkRun command) {
                heldExecutions[0]++;
                return CompletableFuture.completedFuture(null);
            }
        };

        dispatcher.onCommand(new Delivery(order).of(DRAFT)).toCompletableFuture().join();

        assertEquals(0, heldExecutions[0]);
        assertEquals(1, launcher.readOnlyLaunches);
    }

    /**
     * A review run read on the build lane is acked and launched nowhere (harness reviews, step 4): it rides
     * cs.review-runs, and running it here would queue a review behind an hour-long build.
     */
    @Test
    void aReviewRunOnTheBuildLaneLaunchesNothing() {
        Delivery delivery = new Delivery(order);

        dispatcher.onCommand(delivery.of(ReviewRunDispatcherTest.REVIEW)).toCompletableFuture().join();

        assertTrue(delivery.acked, "the record is settled, not redelivered forever");
        assertEquals(0, launcher.launches + launcher.readOnlyLaunches + launcher.reviewLaunches);
        assertTrue(claims.taken.isEmpty(), "and its execute slot stays free for the review lane: " + claims.taken);
        assertTrue(results.sent.isEmpty());
    }

    @Test
    void aRedeliveryIsAckedAndNeverRunAgain() {
        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();
        Delivery again = new Delivery(order);
        dispatcher.onCommand(again.of(EXECUTE)).toCompletableFuture().join();

        assertEquals(1, launcher.launches, "a second unit would spend money twice");
        assertTrue(again.acked, "the redelivery is consumed, not left to be redelivered forever");
        assertEquals(2, results.sent.size(), "nothing is re-emitted for a redelivery");
    }

    @Test
    void anUnexpectedLauncherFailureStillReportsATerminalResult() {
        // A run that reports nothing is indistinguishable from one still working.
        // The catch-all: the exception nobody has reviewed, by definition. Its message therefore
        // gets the same scrub as every other failure detail, which it did not before.
        launcher.failWith = new IllegalStateException(
                "daemon vanished: env=[OPENAI_API_KEY=" + RunLauncherTest.MODEL_KEY + "]");
        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();

        RunResult last = results.sent.getLast();
        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, last);
        assertEquals("WORKER_FAILED", failed.cause());
        assertTrue(failed.detail().contains("daemon vanished"), "the diagnosis must survive");
        assertFalse(failed.detail().contains(RunLauncherTest.MODEL_KEY),
                "a credential reached failure_detail through the dispatcher's catch-all");
        assertTrue(failed.retryable(), "and the answer comes from the cause, not from this call site");
    }

    @Test
    void aResultTheBrokerRefusesIsReplacedByACompactOneAndNeverDeadLettersTheCommand() {
        // The command is acked and claimed before the run; a throw after that could only dead-letter
        // a record that has already run — a phantom the operator is invited to replay into a claim
        // that drops it. The broker refusing the full result gets a compact RunFailed instead.
        results.refuseFinished = true;
        Delivery delivery = new Delivery(order);

        dispatcher.onCommand(delivery.of(EXECUTE)).toCompletableFuture().join();

        assertTrue(delivery.acked);
        assertEquals(null, delivery.nacked, "nothing to nack: the record was already settled");
        RunResult.RunFailed compact = assertInstanceOf(RunResult.RunFailed.class, results.sent.getLast());
        assertEquals("RESULT_UNPUBLISHABLE", compact.cause());
        assertFalse(compact.retryable(), "the run happened; re-running it would spend twice");
    }

    @Test
    void aBrokerThatRefusesEverythingStillNeverDeadLettersTheCommand() {
        // Both the full result and the compact one refused: the loss is logged and the handler
        // returns. A throw here reached SmallRye after the manual ack and dead-lettered a record
        // that had already run.
        results.refuseAll = true;
        Delivery delivery = new Delivery(order);

        dispatcher.onCommand(delivery.of(EXECUTE)).toCompletableFuture().join();

        assertTrue(delivery.acked);
        assertEquals(null, delivery.nacked);
        assertEquals(1, launcher.launches);
        assertTrue(results.sent.isEmpty(), "nothing was accepted, and nothing was thrown");
    }

    @Test
    void aPoisonRecordIsNackedNotAckedAndNotRun() {
        Delivery delivery = new Delivery(order);
        dispatcher.onCommand(delivery.of(null)).toCompletableFuture().join();

        assertFalse(delivery.acked);
        assertInstanceOf(IllegalArgumentException.class, delivery.nacked);
        assertEquals(0, launcher.launches);
        assertTrue(results.sent.isEmpty());
    }

    @Test
    void aCancelIsAcknowledgedWithoutAClaimOrARun() {
        Delivery delivery = new Delivery(order);
        dispatcher.onCommand(delivery.of(new RunCommand.CancelRun(EXECUTE.runId(), "operator"))).toCompletableFuture().join();

        assertTrue(delivery.acked);
        assertNull(delivery.nacked);
        assertEquals(0, launcher.launches);
        assertTrue(claims.taken.isEmpty(), "a cancel must not take the execute slot from a later ExecuteRun");
    }

    @Test
    void theStartedEventNamesTheSandboxNotTheRun() {
        // RunStarted used to be emitted BEFORE the unit was created, so no handle existed and the
        // run id was passed in its place. The one field meant to point an operator at a preserved
        // unit pointed at nothing, and the container label was the documented workaround.
        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();

        RunResult.RunStarted started = (RunResult.RunStarted) results.sent.getFirst();
        assertEquals("container-abc123", started.providerRunId());
        assertNotEquals(started.runId(), started.providerRunId(),
                "the two fields answer different questions; filling one with the other says nothing");
    }

    @Test
    void theLeaseRecordsTheUnitTheLauncherAnnounced() {
        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();

        assertEquals("container-abc123", leases.unitId);
    }

    @Test
    void aUnitTheLauncherDidNotDestroyKeepsItsLeaseAndIsStamped() {
        // The deliberate exception, and the one the watchdog depends on. Releasing here would make
        // the preservation invisible to the control plane all over again.
        //
        // Keyed on what the launcher REPORTS, not on the result's cause. Re-deriving it was wrong
        // on four paths -- an init failure the arm keeps on purpose, a throwing salvage after a
        // publisher failure, a throwing destroy, and anything escaping the loop -- each leaving a
        // sandbox with a live credential and no lease naming it.
        launcher.releasesTheUnit = false;

        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();

        assertFalse(leases.released,
                "a unit kept for inspection must stay leased, or nothing can find it afterwards");
        assertTrue(leases.preserved,
                "and STAMPED, or the heartbeat refreshes it forever and it never goes stale --"
                        + " which is the preservation being invisible all over again");
    }

    @Test
    void aSuccessfulRunWhoseCauseSaysNothingAboutTheUnitStillReleases() {
        // The other half of the inversion. A wire result cannot carry a worker-internal fact, so
        // the observer is the only thing that can say the sandbox is gone.
        launcher.result = new RunResult.RunFinished(EXECUTE.runId(), "refs/heads/spire/x",
                List.of(), List.of(), null, true, List.of());

        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();

        assertTrue(leases.released,
                "an unobserved AGENT is not an unobserved UNIT; the launcher destroyed this one");
    }

    @Test
    void aRunThatNeverCreatedAUnitReleasesItsLease() {
        // A lease with no unit is the deliberate window the take-before-create ordering opens.
        // Once the run is over with nothing created, it is just a row nobody will ever reconcile.
        launcher.unitId = null;
        launcher.releasesTheUnit = false;
        launcher.result = new RunResult.RunFailed(EXECUTE.runId(), "RUNTIME_UNAVAILABLE", "daemon down",
                true, null, List.of());

        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();

        assertTrue(leases.released);
    }

    @Test
    void aLeaseThatCouldNotBeTakenRefusesTheRun() {
        // The one lease write that reports rather than swallows. Every other one happens after the
        // money is spent; this one happens before the unit exists, so continuing without it would
        // produce a sandbox with no lease for the whole life of the run.
        leases.takeSucceeds = false;

        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();

        assertEquals(0, launcher.launches, "nothing may be created without a lease naming it");
        assertEquals(List.of("RunFailed"),
                results.sent.stream().map(r -> r.getClass().getSimpleName()).toList(),
                "and the refusal is reported, so the run does not simply vanish");
    }

    @Test
    void anOrdinaryFailureReleasesItsLease() {
        // The other half. A lease nobody releases becomes an orphan the watchdog will act on, so
        // keeping every failure's lease would make the watchdog chase units that are already gone.
        launcher.result = new RunResult.RunFailed(EXECUTE.runId(), "AGENT_FAILED", "exit 2", false, null, List.of());

        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();

        assertTrue(leases.released);
        assertFalse(LiveSecrets.holds(EXECUTE.runId()), "a gone unit logs nothing more, so its secrets are let go");
    }

    @Test
    void aFailureWhoseUnitSurvivedKeepsItsLeaseWhateverItsCause() {
        // A publisher-reported cause -- PUSH_REJECTED and its siblings -- was NOT in the cause
        // list this used to derive preservation from, so those runs released their lease while
        // their containers were still running. The cause is now irrelevant; only the report counts.
        launcher.releasesTheUnit = false;
        launcher.result = new RunResult.RunFailed(EXECUTE.runId(), "PUSH_REJECTED", "forge said no",
                false, null, List.of());

        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();

        assertFalse(leases.released);
        assertTrue(leases.preserved);
        // A surviving unit can still log; its secrets stay scrubbed until the watchdog reaps it.
        assertTrue(LiveSecrets.holds(EXECUTE.runId()));
        LiveSecrets.forget(EXECUTE.runId());
    }

    @Test
    void aRunIsRegisteredWhileItExecutesAndForgottenAfterwards() {
        // The registry is what lets a cancel on the control topic reach a run the ordered blocking
        // command channel is still holding. Registered the instant the sandbox exists, so the
        // window in which a cancel cannot reach the run is the container's creation and nothing
        // more; forgotten at the end, so a late cancel cannot resurrect a destroyed handle.
        // Both halves. Asserting only the second passes when the run was never registered at all,
        // which a mutation proved: deleting registry.register from LeaseKeeper.unitCreated left this
        // green while the cancel path and the watchdog's one absolute exemption both went inert.
        launcher.onLaunch = () -> {
            assertTrue(registry.isExecuting(EXECUTE.runId()), "live while the launcher holds it");
            assertEquals(1, registry.size());
        };

        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();

        assertEquals(0, registry.size(), "a finished run is not live work");
    }

    @Test
    void aCancelledRunIsReportedCancelledRatherThanBroken() {
        // Cancelling kills the agent, so the launcher sees a non-zero exit and classifies an
        // ordinary agent failure. That is true of what it observed and wrong about what happened:
        // an operator who stopped a run must not be told it broke, and CANCELLED is not retryable
        // while the causes it would otherwise be given are.
        launcher.result = new RunResult.RunFailed(EXECUTE.runId(), "AGENT_FAILED", "exit 137", false, null, List.of());
        launcher.onLaunch = () -> registry.cancel(EXECUTE.runId());

        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();

        RunResult.RunFailed reported = (RunResult.RunFailed) results.sent.getLast();
        assertEquals(RunFailureCause.CANCELLED, RunFailureCause.of(reported.cause()));
        assertFalse(reported.retryable(), "a run somebody stopped must not be retried on its own");
    }

    @Test
    void aCancelThatRacedASuccessfulPushDoesNotUndoIt() {
        // A cancel arriving in the last second of a successful push did not un-push anything.
        // Rewriting a delivered branch as cancelled would lose the one fact an operator needs.
        launcher.onLaunch = () -> registry.cancel(EXECUTE.runId());

        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();

        assertInstanceOf(RunResult.RunFinished.class, results.sent.getLast());
    }

    @Test
    void aCancelledRunKeepsWhatTheAgentSpent() {
        // The tokens were bought before the operator stopped it, and this failure is the only
        // record of them that reaches the orchestrator.
        launcher.result = new RunResult.RunFailed(EXECUTE.runId(), "AGENT_FAILED", "exit 137", false,
                java.util.Map.of("INPUT", 1200L), List.of());
        launcher.onLaunch = () -> registry.cancel(EXECUTE.runId());

        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();

        RunResult.RunFailed reported = (RunResult.RunFailed) results.sent.getLast();
        assertEquals(1200L, reported.tokenUsage().get("INPUT"));
    }

    /**
     * A run cancelled before it started never gets a sandbox.
     *
     * <p>The window this closes is the one no memory can cover. {@code RunRegistry} is populated
     * only once {@code create} RETURNS, and create blocks on the init clone for up to fifteen
     * minutes, so a cancel for a run that is queued on the topic, cloning, or dispatch-uncertain
     * with its record unconsumed found nothing live and did nothing at all — while the endpoint had
     * already answered 202. Two prior reviews each closed the half they could see, one the executing
     * case and one the uncertain one, and the gap was before either.
     *
     * <p>Asserted on the LAUNCHER, not on the reported result: a run that reports CANCELLED while
     * still having created a unit, taken a lease and been handed a model credential has done the
     * expensive part of exactly what the operator stopped.
     */
    @Test
    void aRunCancelledBeforeItStartedIsNeverLaunched() {
        claims.taken.add(EXECUTE.runId() + "/" + RunDispatcher.CANCEL_SLOT);

        Delivery delivery = new Delivery(order);
        dispatcher.onCommand(delivery.of(EXECUTE)).toCompletableFuture().join();

        assertEquals(0, launcher.launches, "no agent may run for a cancelled dispatch");
        assertFalse(order.contains("lease"),
                "and no lease either — a lease with no unit is a row the watchdog has to reconcile "
                        + "for a run that is never going to exist: " + order);
        assertTrue(delivery.acked, "the record is settled: redelivering it would only be refused again");

        RunResult.RunFailed reported = (RunResult.RunFailed) results.sent.getLast();
        assertEquals(RunFailureCause.CANCELLED.name(), reported.cause(),
                "an operator who stopped a run must not be told it broke");
    }

    /**
     * The cancel claim is READ, never consumed.
     *
     * <p><b>An earlier version of this test could not fail for the property it names.</b> It
     * delivered the same command twice and asserted the launcher never ran — but the second
     * delivery never reaches the cancel check at all, because {@code claim(EXECUTE_SLOT)} returns
     * false and the handler returns as a redelivery. Swapping {@code taken} for {@code claim} — the
     * exact mutation it existed to catch — left it green.
     *
     * <p>So the property is asserted where it lives: the slot is still present after the read, and
     * exactly one slot was ever claimed. Consuming it would let a redelivery that re-arms the
     * execute slot start the run the operator stopped.
     */
    @Test
    void theCancelClaimSurvivesTheReadThatFoundIt() {
        String cancel = EXECUTE.runId() + "/" + RunDispatcher.CANCEL_SLOT;
        claims.taken.add(cancel);

        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();

        assertTrue(claims.taken.contains(cancel),
                "the cancel must outlive the read; a consumed slot is a cancel that stops exactly"
                        + " one delivery of a command the broker may redeliver");
        assertEquals(List.of(EXECUTE.runId() + "/" + RunDispatcher.EXECUTE_SLOT, cancel),
                List.copyOf(claims.taken),
                "only the execute slot may be CLAIMED; the cancel slot is read");
    }

    /**
     * A cancel that arrives while {@code create} is blocked still stops the unit.
     *
     * <p><b>The window one read left open.</b> {@code create} blocks on an image pull and an init
     * clone — ten and fifteen minutes on the Docker arm — and the registry a cancel normally
     * reaches is populated only when it returns. A cancel in there found nothing registered, wrote
     * the claim, and nothing read it again: the run spent its whole wall clock and the operator had
     * a 202. One read had moved the defect, not removed it.
     *
     * <p>The fake makes the claim appear on the first read, which is the only way to express
     * "arrived after the dispatcher looked and before the unit existed".
     */
    @Test
    void aCancelArrivingWhileTheUnitIsBeingCreatedStopsIt() {
        claims.appearAfterFirstRead = EXECUTE.runId() + "/" + RunDispatcher.CANCEL_SLOT;

        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();

        assertEquals(1, launcher.launches, "the run had already started; this is not the queued case");
        assertEquals(List.of(launcher.unitId),
                runtime.cancelled.stream().map(RunHandle::providerRunId).toList(),
                "the unit must be stopped once the cancel becomes visible, or the agent runs to its"
                        + " wall clock after an operator stopped it");
    }

    /**
     * A cancel that stopped a unit while {@code create} still ran (the Kubernetes arm reads its cancel mark between
     * steps) makes the create fail, so no unit is announced and the registry never hears of the cancel. Only the claim
     * says why; without reading it the run is RUNTIME_UNAVAILABLE, which is retried.
     */
    @Test
    void aCreateStoppedByACancelIsReportedCancelledNotRetried() {
        claims.appearAfterFirstRead = EXECUTE.runId() + "/" + RunDispatcher.CANCEL_SLOT;
        launcher.unitId = null;
        launcher.result = new RunResult.RunFailed(EXECUTE.runId(), RunFailureCause.RUNTIME_UNAVAILABLE.name(),
                "the run was cancelled before its unit pod was created", true, null, List.of());

        dispatcher.onCommand(new Delivery(order).of(EXECUTE)).toCompletableFuture().join();

        RunResult.RunFailed reported = (RunResult.RunFailed) results.sent.getLast();
        assertEquals(RunFailureCause.CANCELLED, RunFailureCause.of(reported.cause()));
        assertFalse(reported.retryable(), "a run somebody stopped must not be retried on its own");
    }

    /**
     * An unreadable claim table ends the run terminally instead of silently.
     *
     * <p>The read fails CLOSED by throwing, which is the right direction. But it happens PAST the
     * ack, where this class's own rule is that nothing may throw: the record is settled, the
     * execute slot is claimed, and an escape leaves the run in `queued` for ever with every
     * redelivery refused. The lease guard below it always had this shape; this read did not.
     */
    @Test
    void anUnreadableClaimTableEndsTheRunRatherThanEscaping() {
        claims.readFailsWith = new IllegalStateException("could not read the cancel claim");

        Delivery delivery = new Delivery(order);
        assertDoesNotThrow(() -> dispatcher.onCommand(delivery.of(EXECUTE)).toCompletableFuture().join());

        assertEquals(0, launcher.launches, "a run whose cancel cannot be read must not start");
        RunResult.RunFailed reported = (RunResult.RunFailed) results.sent.getLast();
        assertEquals(RunFailureCause.WORKER_FAILED.name(), reported.cause(),
                "a run that reports nothing is indistinguishable from one still working");
    }
}
