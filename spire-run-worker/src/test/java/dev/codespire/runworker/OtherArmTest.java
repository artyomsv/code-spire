package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A worker of one arm, with the build lane on, and the rows of a dead worker of the other arm (artyomsv/code-spire#677). It
 * sees nothing of that arm, so what it ends there it cannot stop or remove.
 */
@QuarkusTest
class OtherArmTest extends TwoWorkersCase {

    /**
     * The sibling is the host TEST-host-a of the arm DOCKER. A row of another arm names no host here, as an older worker wrote
     * it. No check names one, so the arm of its build decides.
     */
    private void isHeldBy(String arm, String runId) {
        change("UPDATE runworker.work_verify SET ran_on=NULL WHERE run_id=?", runId);
        String host = arm.equals("'DOCKER'") ? "'docker:" + TestHosts.APPLICATION + "'" : "NULL";
        change("UPDATE runworker.work_run SET held_on=" + host + ",held_by=" + arm + " WHERE run_id=?", runId);
    }

    private RunCommand.VerifyWork aDeadWorkersCheck() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);
        ownerIsDead(check.runId());
        return check;
    }

    @Test
    void aSilentCheckOfTheOtherArmIsLeftToThatArm() {
        RunCommand.VerifyWork check = aDeadWorkersCheck();
        isHeldBy("'KUBERNETES'", check.runId());

        other.worker.checks.recover();
        assertFalse(isReported(check));
        assertEquals(List.of(), fixture.runtime.removals);

        isHeldBy("'DOCKER'", check.runId());
        other.worker.checks.recover();
        assertEquals(List.of(check.attemptId()), fixture.runtime.removals, "a worker of its arm still finds it");
    }

    @Test
    void aSilentCheckWhoseBuildNoArmHoldsIsEnded() {
        RunCommand.VerifyWork check = aDeadWorkersCheck();
        isHeldBy("NULL", check.runId());

        other.worker.checks.recover();

        assertEquals(COULD_NOT_RUN, reasonOf(check));
    }

    @Test
    void aSilentCheckOfABuildWithoutARowIsEnded() {
        RunCommand.VerifyWork check = aDeadWorkersCheck();
        change("DELETE FROM runworker.work_run WHERE run_id=?", check.runId());

        other.worker.checks.recover();

        assertEquals(COULD_NOT_RUN, reasonOf(check));
    }

    /** It took the command from the shared topic and could not write the end. While it lives nobody else may end the row. */
    @Test
    void aWorkerEndsItsOwnCheckOfTheOtherArmsBuild() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);
        isHeldBy("'KUBERNETES'", check.runId());

        fixture.checks.recover();

        assertEquals(COULD_NOT_RUN, reasonOf(check));
    }

    /** One stale time is a minute here, so another arm waits for 12 minutes. */
    private boolean isAbandoned(RunCommand.ExecuteWorkRun build, Runnable stop) {
        RunResult.RunFailed failure = new RunResult.RunFailed(build.runId(), "SALVAGE_FAILED", "TEST", false, null, List.of());
        return runs.abandonBuild(failure, Instant.now().minusSeconds(60), stop);
    }

    private RunCommand.ExecuteWorkRun aBuildThatWasSilentFor(int minutes, String arm) {
        RunCommand.ExecuteWorkRun build = fixture.command();
        assertTrue(runs.claim(build).isClaimed());
        change("UPDATE runworker.work_run SET updated_at=now()-interval '" + minutes + " minutes' WHERE run_id=?", build.runId());
        isHeldBy(arm, build.runId());
        return build;
    }

    /** Its agent may still run, and only a worker of its arm can stop it. */
    @Test
    void anUnfinishedBuildOfTheOtherArmIsNotAbandoned() {
        RunCommand.ExecuteWorkRun build = aBuildThatWasSilentFor(11, "'KUBERNETES'");

        assertFalse(isAbandoned(build, () -> fail("another arm holds it")));

        assertEquals("building", rowOf(build).state());
        isHeldBy("'DOCKER'", build.runId());
        assertTrue(isAbandoned(build, () -> { }), "a worker of its arm does not wait");
    }

    /** No worker of its arm came. Without an end its item would wait for ever. */
    @Test
    void anUnfinishedBuildThatNobodyEndsIsAbandonedByTheOtherArm() {
        RunCommand.ExecuteWorkRun build = aBuildThatWasSilentFor(13, "'KUBERNETES'");
        List<String> stops = new ArrayList<>();

        assertTrue(isAbandoned(build, () -> stops.add("TEST stopped")));

        assertEquals("finished", rowOf(build).state());
        assertEquals(List.of("TEST stopped"), stops);
    }

    /** A long build has an old row, so its lease says when its worker was last alive. */
    @Test
    void aLongBuildOfTheOtherArmIsJudgedByItsLease() {
        RunCommand.ExecuteWorkRun build = aBuildThatWasSilentFor(600, "'KUBERNETES'");
        assertTrue(leases.take(build.runId()));
        change("UPDATE runworker.run_lease SET heartbeat_at=now()-interval '11 minutes' WHERE run_id=?", build.runId());

        assertFalse(isAbandoned(build, () -> fail("its worker was alive 11 minutes ago")));
    }

    @Test
    void anUnfinishedBuildWithoutAnArmIsAbandonedAsBefore() {
        RunCommand.ExecuteWorkRun build = aBuildThatWasSilentFor(2, "NULL");

        assertTrue(isAbandoned(build, () -> { }));
    }
}
