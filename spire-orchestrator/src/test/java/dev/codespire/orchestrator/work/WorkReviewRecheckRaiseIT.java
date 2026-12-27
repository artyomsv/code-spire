package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkLimitRaise;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.contract.work.WorkProgress;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

/** An item with checks left whose policy was saved, or whose limits were raised, since its hand-off (artyomsv/code-spire#755). */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewRecheckRaiseIT extends WorkReviewRecheckFixture {
    /** A saved policy is observed after the hand-off; the item still waits in it. */
    @Test void checksLeftSurviveAPolicySave() throws Exception {
        String id = delivered(61);
        String first = mixed(id).runId();
        saveCeiling("autonomous");
        observedAgain(id);
        assertEquals("POLICY_OBSERVED", store.load(id).milestone());
        assertEquals(200, transitions.resume(id, store.history(id).size(), false).status());
        observer.advance(id);
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        assertNotEquals(first, fix.runId());
        assertNamesTheTest(fix);
    }

    /** The first repair uses the last 9 seconds of the item's time. No profile has a number of repairs, so none can be adopted. */
    @Test void checksLeftAreRepairedAfterAnAdoptedRaise() throws Exception {
        String id = delivered(61);
        wallUsed(id, 7200 - 9);
        mixed(id);
        assertEquals("maxWallClockSeconds", resource.get(id).limitStop().limit());
        WorkPolicyLimits moreTime = new WorkPolicyLimits(3600, 5, 20, 14400, 2_000_000, 40, Set.of("TEST-sensitive/**"));
        new LimitRaiseCalls.MappedLabel(policies, repository, "TEST-autonomous-land").limitedTo(moreTime);
        extraProfiles.add(LimitRaiseCalls.newCeiling(policies, repository, moreTime).id());
        observedAgain(id);
        assertEquals("POLICY_OBSERVED", store.load(id).milestone());
        LimitRaiseCalls.post(id, store.history(id).size(), LimitRaiseCalls.Raise.adoptedLimits(
                new WorkLimitRaise.Numbers(3600, 5, 20, 14400, 2_000_000, 40, 15))).statusCode(200);
        repairedAgain(id, 2);
    }

    /**
     * Under a ceiling that clamps the item, the raise writes a POLICY_CLAMPED before it; under its own profile it does not.
     * Only a build in the grant changes the limits of the policy, and so writes that event.
     */
    @ParameterizedTest @ValueSource(strings = {"autonomous-two-runs", "autonomous"})
    void checksLeftAreRepairedAfterMoreRepairs(String ceiling) throws Exception {
        saveCeiling(ceiling);
        String id = delivered(61, "autonomous-two-runs");
        repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM - 1);
        mixed(id);
        LimitRaiseCalls.post(id, store.history(id).size(), new LimitRaiseCalls.Raise(false, 1, 1,
                new WorkLimitRaise.Numbers(3600, 3, 20, 7200, 2_000_000, 40, 16))).statusCode(200);
        List<String> milestones = WorkItemTransitions.facts(store.history(id)).stream().map(WorkItemEvent::milestone).toList();
        int raise = milestones.indexOf("LIMITS_RAISED");
        assertEquals("autonomous".equals(ceiling), "POLICY_CLAMPED".equals(milestones.get(raise - 1)));
        repairedAgain(id, 16);
    }

    /** @param repairs the number of repairs that the item has used then */
    private void repairedAgain(String id, long repairs) throws Exception {
        observer.advance(id);
        assertEquals(HEAD, dispatchedFix().execution().baseCommit());
        assertEquals(1, store.load(id).progress().runs());
        assertEquals(repairs, store.load(id).progress().repairs());
        assertEquals(1, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=? AND superseded", id));
    }
}
