package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.junit.QuarkusTest;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What a worker with the build lane off does with a check whose worker is dead and whose build only a store has
 * (artyomsv/code-spire#677). The watchdog looks at units, and such a build has none.
 */
@QuarkusTest
class LaneOffCheckTest extends TwoWorkersCase {

    private RunCommand.VerifyWork check;

    @BeforeEach
    void leaveACheckBehind() {
        check = HeldBuildFixture.checkOf(fixture.waiting());
        verifies.claim(check);
        fixture.runtime.isUnitKept = false;
        fixture.runtime.isListed = false;
        ((FakeStoredBuilds) other.worker.checks.stored).isConfirmed = true;
        other.worker.checks.buildLane = BuildLaneTest.lane("off");
    }

    /** The stale time of this test is one day. */
    private void silentForDays(int days) {
        change("UPDATE runworker.work_verify SET owner_seen_at=now()-interval '" + days + " days' WHERE run_id=?", check.runId());
    }

    private void assertLeftAlone() {
        other.worker.checks.recover();
        assertFalse(isReported(check));
        assertEquals(List.of(), fixture.runtime.removals);
    }

    @Test
    void aCheckThatNobodyEndedForLongIsEnded() {
        silentForDays(13);

        other.worker.checks.recover();

        assertEquals(COULD_NOT_RUN, reasonOf(check));
        assertEquals(List.of(check.attemptId()), fixture.runtime.removals);
    }

    /** A worker that takes checks may still come and end it. */
    @Test
    void aCheckThatIsSilentForLessIsLeftAlone() {
        silentForDays(11);

        assertLeftAlone();
    }

    /** As one of an older worker. Then the arm of its build decides. */
    private void theCheckNamesNoHost() {
        change("UPDATE runworker.work_verify SET ran_on=NULL WHERE run_id=?", check.runId());
    }

    /** This worker sees nothing of that arm, so it could report the check and not remove it. */
    @Test
    void aCheckOfAnotherArmsBuildIsLeftAlone() {
        silentForDays(13);
        theCheckNamesNoHost();
        change("UPDATE runworker.work_run SET held_by='KUBERNETES' WHERE run_id=?", check.runId());

        assertLeftAlone();
    }

    @Test
    void aCheckWhoseBuildNoArmHoldsIsLeftAlone() {
        silentForDays(13);
        theCheckNamesNoHost();
        change("UPDATE runworker.work_run SET held_by=NULL WHERE run_id=?", check.runId());

        assertLeftAlone();
    }
}
