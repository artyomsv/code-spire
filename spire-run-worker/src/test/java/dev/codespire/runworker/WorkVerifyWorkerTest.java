package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.*;
import org.junit.jupiter.api.Test;

import java.util.*;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.*;

/** Worker decisions with fake storage and runtime; the containers have their own Docker proof. */
class WorkVerifyWorkerTest extends VerifyWorkerCase {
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
