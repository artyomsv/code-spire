package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunVerification;
import dev.codespire.contract.work.WorkVerification;
import dev.codespire.runtime.*;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** Worker decisions with fake storage and runtime; the containers have their own Docker proof. */
class WorkVerifyWorkerTest {
    final RunCommand.ExecuteWorkRun held = HeldRunLauncherTest.COMMAND;
    final UUID attempt = UUID.randomUUID();
    final RunCommand.VerifyWork command = new RunCommand.VerifyWork(held.runId(), held.work(), attempt, HeldRunLauncherTest.HEAD, List.of("TEST-check"), 60);
    final Map<UUID, RunCommand.VerifyWork> running = new LinkedHashMap<>();
    final List<RunVerification.RunWorkVerified> finished = new ArrayList<>(), unsent = new ArrayList<>(), reported = new ArrayList<>();
    final Set<UUID> claimed = new HashSet<>();
    final List<UUID> removed = new ArrayList<>();
    /** The attempts whose removal is not owed any more. */
    final List<UUID> cleaned = new ArrayList<>();
    boolean removalFails;
    BooleanSupplier mayGoOn;
    /** What happens while the checks run. */
    Runnable duringChecks = () -> { };
    boolean heldPresent = true, unitPresent = true, revoked, cancelled, reportAccepted = true, verifyThrows;
    dev.codespire.runtime.RuntimeCallFailedException runtimeRefusal;
    /** Whether the row of the check still names this worker. */
    boolean isMine = true;
    /** The checks that this worker's recovery took over. */
    final List<UUID> takenOver = new ArrayList<>();
    int verifies;
    /** Older checks of the same build, and whether they could be ended. The rule itself is proven by HeldBuildUsersTest. */
    List<UUID> others = List.of();
    boolean othersEnd = true;
    VerifyRun observation = new VerifyRun(HeldRunLauncherTest.HEAD, VerifyRun.Prepare.PREPARED, List.of(new VerifyRun.Check(0, 5, List.of("TEST-ok"))), false);

    final WorkVerifyStore store = new WorkVerifyStore() {
        // Every method the worker reaches is answered here; the parent would open a database.
        @Override HeldClaim claim(RunCommand.VerifyWork verify) {
            if (!claimed.add(verify.attemptId())) return HeldClaim.REDELIVERED;
            running.put(verify.attemptId(), verify);
            return HeldClaim.claimed(others);
        }
        @Override public boolean finish(RunVerification.RunWorkVerified result) {
            if (!isMine || running.remove(result.verification().attemptId()) == null) return false;
            finished.add(result); unsent.add(result);
            return true;
        }
        @Override public List<RunVerification.RunWorkVerified> unsent() { return List.copyOf(unsent); }
        @Override public void sent(UUID id) { unsent.removeIf(result -> result.verification().attemptId().equals(id)); }
        @Override public List<RunCommand.VerifyWork> endable(Set<UUID> inHand) { return List.copyOf(running.values()); }
        @Override public boolean takeOver(UUID id) { takenOver.add(id); return true; }
        @Override public boolean isMine(UUID id) { return isMine; }
        @Override public void giveUp(UUID id) { throw new AssertionError("no test here stops a check that runs"); }
    };
    final WorkRunStore runs = new WorkRunStore() {
        @Override public Optional<Held> find(String id) {
            return heldPresent ? Optional.of(new Held(held, null, "TEST-unit", "ready", null, null, null, Instant.now())) : Optional.empty();
        }
        @Override public boolean revoked(RunCommand.ExecuteWorkRun execution) { return revoked; }
    };
    class Runtime extends RunLauncherTest.FakeRuntime implements PublicationRuntime {
        @Override public List<RunHandle> discoverUnits() { return unitPresent ? List.of(new RunHandle(held.runId(), "TEST-unit")) : List.of(); }
        @Override public RunHandle createHeld(RunUnitSpec spec, PublicationKey key) { throw new AssertionError("verify creates no build"); }
        @Override public boolean publicationHeld(RunHandle run) { return true; }
        @Override public Finalization publishHeld(RunHandle run, PublicationKey key, UUID permit, RunUnitSpec spec,
                                                  java.util.function.Consumer<String> lines, BooleanSupplier allowed) { throw new AssertionError("verify publishes nothing"); }
        @Override public void destroyHeld(RunHandle run, PublicationKey key) { throw new AssertionError("verify keeps the held build"); }
        @Override public VerifyRun verifyHeld(RunHandle run, PublicationKey key, VerifyUnitSpec spec, BooleanSupplier mayContinue) {
            verifies++;
            mayGoOn = mayContinue;
            duringChecks.run();
            assertEquals(held.work().publicationKey(), key.value());
            if (runtimeRefusal != null) throw runtimeRefusal;
            if (verifyThrows) throw new IllegalStateException("TEST daemon refused");
            return observation;
        }
        @Override public void removeVerify(RunHandle run, UUID id) {
            removed.add(id);
            if (removalFails) throw new IllegalStateException("TEST daemon refused");
        }
    }
    final WorkVerifyWorker worker = new WorkVerifyWorker();

    @BeforeEach void wire() {
        worker.buildLane = BuildLaneTest.lane("on");
        worker.store = store;
        worker.runs = runs;
        worker.stored = new FakeStoredBuilds();
        worker.failures = new FakeRunFailures();
        worker.runtime = new Runtime();
        worker.users = new HeldBuildUsers() {
            @Override boolean end(String heldRunId, List<UUID> attempts, java.time.Duration limit) {
                assertEquals(held.runId(), heldRunId);
                assertEquals(others, attempts);
                return othersEnd;
            }
            @Override boolean hasBegunToRemove(UUID id) { return false; }
            @Override void cleaned(UUID id) {
                assertFalse(running.containsKey(id), "a check is cleaned only once its row says that it is over");
                cleaned.add(id);
            }
        };
        worker.claims = new RunClaimStore() {
            @Override public boolean taken(String runId, String slot) { return cancelled && slot.equals(RunDispatcher.CANCEL_SLOT); }
        };
        worker.registry = new RunRegistry();
        worker.successors = new HeldUnitSuccessors() {
            @Override public VerifyUnitSpec verifyUnit(RunCommand.ExecuteWorkRun execution, RunCommand.VerifyWork verify) { return null; /* the fake runtime reads no topology */ }
        };
        worker.reporter = new RunVerificationReporter() {
            @Override public boolean report(RunVerification result) { if (reportAccepted) reported.add((RunVerification.RunWorkVerified) result); return reportAccepted; }
        };
    }

    void execute(RunCommand.VerifyWork verify) {
        worker.execute(Message.of((RunCommand) verify, () -> CompletableFuture.completedFuture(null)), verify).toCompletableFuture().join();
    }
    WorkVerification only() { assertEquals(1, finished.size()); return finished.getFirst().verification(); }

    @Test void aPassingVerifyIsStoredThenReported() {
        execute(command);
        assertTrue(only().passed());
        assertEquals(1, reported.size());
        assertEquals(List.of(attempt), removed, "the verify unit is removed after it ran");
        assertEquals(List.of(attempt), cleaned);
    }
    /** The next user of the build removes it: the row says so only while it is not cleaned. */
    @Test void aRemovalThatFailedStaysOwed() {
        removalFails = true;
        execute(command);
        assertTrue(only().passed(), "the result stands");
        assertEquals(List.of(), cleaned);
    }
    @Test void aRecoveredVerifyIsCleanedOnlyWhenItWasRemoved() {
        removalFails = true;
        running.put(attempt, command);
        worker.recover();
        assertEquals(1, finished.size());
        assertEquals(List.of(), cleaned, "its removal failed");
        removalFails = false;
        UUID second = UUID.randomUUID();
        running.put(second, new RunCommand.VerifyWork(held.runId(), held.work(), second, HeldRunLauncherTest.HEAD, List.of("TEST-check"), 60));
        worker.recover();
        assertEquals(List.of(second), cleaned);
    }
    /** Another worker may hold the build: this one removed nothing, so it records nothing. */
    @Test void aRecoveredVerifyWhoseBuildIsNotHereStaysOwed() {
        unitPresent = false;
        running.put(attempt, command);
        worker.recover();
        assertEquals(1, finished.size());
        assertEquals(List.of(), cleaned);
    }
    @Test void aRedeliveredVerifyClaimsOnceAndRunsOnce() {
        execute(command);
        execute(command);
        assertEquals(1, verifies);
        assertEquals(1, finished.size());
    }
    @Test void aHeldRunThisWorkerDoesNotHoldIsCheckpointMissing() {
        heldPresent = false;
        execute(command);
        assertEquals("checkpoint_missing", only().reason());
        assertEquals(0, verifies);
    }
    @Test void aMissingLocalUnitIsCheckpointMissing() {
        unitPresent = false;
        execute(command);
        assertEquals("checkpoint_missing", only().reason());
    }
    @Test void aCheckThatCannotEndAnOlderOneCouldNotRun() {
        others = List.of(UUID.randomUUID());
        othersEnd = false;
        execute(command);
        assertEquals("verify_could_not_run", only().reason());
        assertEquals(0, verifies);
        assertEquals(List.of(attempt), cleaned, "it made nothing, so nobody waits for it");
    }
    @Test void aCancelledHeldBuildCouldNotRun() {
        cancelled = true;
        execute(command);
        assertEquals("verify_could_not_run", only().reason());
        assertEquals(0, verifies);
    }
    /** 137 is the code of a kill, and also one that a check can end with by itself. Only a stop tells them apart. */
    @Test void aCheckThatAStopKilledIsNoFailureOfTheCode() {
        observation = new VerifyRun(HeldRunLauncherTest.HEAD, VerifyRun.Prepare.PREPARED, List.of(new VerifyRun.Check(137, 5, List.of())), false);
        execute(command);
        assertEquals("check_failed", finished.getLast().verification().reason(), "nobody stopped this one");
        duringChecks = () -> cancelled = true;
        execute(new RunCommand.VerifyWork(held.runId(), held.work(), UUID.randomUUID(), HeldRunLauncherTest.HEAD, List.of("TEST-check"), 60));
        assertEquals("verify_could_not_run", finished.getLast().verification().reason());
    }
    @Test void aCancelOrARevocationDuringACheckStopsIt() {
        execute(command);
        assertTrue(mayGoOn.getAsBoolean());
        cancelled = true;
        assertFalse(mayGoOn.getAsBoolean());
        cancelled = false;
        revoked = true;
        assertFalse(mayGoOn.getAsBoolean());
    }
    /** An arm asks this before it makes its first object, so a worker that was taken for dead makes none. */
    @Test void aCheckThatAnotherWorkerTookOverDoesNotGoOn() {
        List<Boolean> asked = new ArrayList<>();
        duringChecks = () -> {
            asked.add(mayGoOn.getAsBoolean());
            isMine = false;
            asked.add(mayGoOn.getAsBoolean());
        };
        execute(command);
        assertEquals(List.of(true, false), asked);
        assertEquals(List.of(), finished, "the other worker answers for it");
        assertEquals(List.of(), cleaned, "and records its removal");
    }
    /** The worker that checks is often not the one that built, and only that one held the build's credentials. */
    @Test void theCredentialOfACheckIsScrubbedAndForgotten() {
        String key = held.runId() + WorkVerifyWorker.CHECK_SECRETS + attempt;
        List<String> logged = new ArrayList<>();
        duringChecks = () -> logged.add(LiveSecrets.clean("TEST said TEST-held-secret-0123456789"));
        verifyThrows = true;
        execute(command);
        assertEquals(1, logged.size());
        assertFalse(logged.getFirst().contains("TEST-held-secret-0123456789"), logged.getFirst());
        assertFalse(LiveSecrets.holds(key));
    }
    @Test void aStoppingWorkerTakesNoCheckOver() {
        running.put(attempt, command);
        worker.registry.stop();
        worker.recover();
        assertEquals(List.of(), takenOver);
        assertEquals(List.of(), finished);
    }
    @Test void aRevokedHeldBuildCouldNotRun() {
        revoked = true;
        execute(command);
        assertEquals("verify_could_not_run", only().reason());
        assertEquals(0, verifies);
    }
    @Test void noCommandsRunsNothing() {
        execute(new RunCommand.VerifyWork(held.runId(), held.work(), attempt, HeldRunLauncherTest.HEAD, List.of(), 60));
        assertEquals("no_checks_declared", only().reason());
        assertEquals(0, verifies);
    }
    @Test void aVerifyThatThrowsCouldNotRunAndIsStillRemoved() {
        verifyThrows = true;
        execute(command);
        assertEquals("verify_could_not_run", only().reason());
        assertEquals(List.of(attempt), removed);
    }
    /** The gate can name a full quota; any other refused call keeps the general reason. */
    @Test void aFullQuotaIsNamedAndTheAttemptIsStillRemoved() {
        runtimeRefusal = dev.codespire.runtime.RuntimeCallFailedException.quotaFull("TEST full");
        execute(command);
        assertEquals("runtime_quota_full", only().reason());
        assertEquals(List.of(attempt), removed);
    }
    @Test void aFullQuotaAfterAnotherHeadIsReportedAsAMissingCheckpoint() {
        observation = new VerifyRun("c".repeat(40), VerifyRun.Prepare.NO_ROOM, List.of(), false);
        execute(command);
        assertEquals("checkpoint_missing", only().reason());
    }
    @Test void anotherRefusedCallCouldNotRun() {
        runtimeRefusal = new dev.codespire.runtime.RuntimeCallFailedException("TEST refused");
        execute(command);
        assertEquals("verify_could_not_run", only().reason());
    }
    /** Checks that need a proxy the deployment has not: the gate says "could not run", and the attempt is removed. */
    @Test void aRefusedVerifyCouldNotRunAndIsStillRemoved() {
        worker.successors = new HeldUnitSuccessors() {
            @Override public VerifyUnitSpec verifyUnit(RunCommand.ExecuteWorkRun execution, RunCommand.VerifyWork verify) {
                throw new dev.codespire.runtime.UnitRefusedException(verify.runId(), "TEST-refusal");
            }
        };
        execute(command);
        assertEquals("verify_could_not_run", only().reason());
        assertEquals(0, verifies);
        assertEquals(List.of(attempt), removed);
    }
    @Test void aVerifyLostToARestartIsReportedAsCouldNotRun() {
        running.put(attempt, command);
        worker.recover();
        assertEquals("verify_could_not_run", only().reason());
        assertEquals(List.of(attempt), removed);
        assertEquals(1, reported.size());
    }
    /** It may have no way to the held builds, so it does not end the check of a dead worker either. */
    @Test void aWorkerOffTheBuildLaneLeavesAnotherWorkersVerifyAlone() {
        worker.buildLane = BuildLaneTest.lane("off");
        running.put(attempt, command);
        worker.recover();
        assertEquals(List.of(), finished);
        assertEquals(Set.of(attempt), running.keySet());
        assertEquals(List.of(), reported);
    }
    @Test void aRunningVerifyIsNotRecoveredUnderItself() {
        observation = null;
        worker.runtime = new Runtime() {
            @Override public VerifyRun verifyHeld(RunHandle run, PublicationKey key, VerifyUnitSpec spec, BooleanSupplier mayContinue) {
                worker.recover();   // a recovery sweep while this verify is still running
                return new VerifyRun(HeldRunLauncherTest.HEAD, VerifyRun.Prepare.PREPARED, List.of(new VerifyRun.Check(0, 5, List.of())), false);
            }
        };
        execute(command);
        assertTrue(only().passed(), "the live verify's own result stands");
    }
    /**
     * Review of PR #184 (H-1): the orphan watchdog stops a held build nobody executes, and its stop reaches the
     * verify container. The one exemption it never questions is a run this process executes.
     */
    @Test void aLiveVerifyIsExecutingUntilItEnds() {
        List<Boolean> executingDuringCheck = new ArrayList<>();
        worker.runtime = new Runtime() {
            @Override public VerifyRun verifyHeld(RunHandle run, PublicationKey key, VerifyUnitSpec spec, BooleanSupplier mayContinue) {
                executingDuringCheck.add(worker.registry.isExecuting(held.runId()));
                return observation;
            }
        };
        execute(command);
        assertEquals(List.of(true), executingDuringCheck, "the watchdog must see the checked build as executing");
        assertFalse(worker.registry.isExecuting(held.runId()), "a finished verify leaves no live run behind");
    }
    @Test void anUnacknowledgedResultStaysUnsentAndIsResent() {
        reportAccepted = false;
        execute(command);
        assertEquals(1, unsent.size());
        reportAccepted = true;
        worker.flush();
        assertTrue(unsent.isEmpty());
        assertEquals(1, reported.size());
    }
}
