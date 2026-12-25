package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkLimitRaise;
import dev.codespire.contract.work.WorkPolicyLimits;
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

    @Test void checksLeftAreRepairedAfterAnAdoptedRaise() throws Exception {
        String id = delivered(61, "autonomous-two-runs");
        mixed(id);
        new LimitRaiseCalls.MappedLabel(policies, repository, "TEST-autonomous-two-runs")
                .limitedTo(new WorkPolicyLimits(3600, 5, 20, 7200, 2_000_000, 40, Set.of("TEST-sensitive/**")));
        observedAgain(id);
        assertEquals("POLICY_OBSERVED", store.load(id).milestone());
        LimitRaiseCalls.post(id, store.history(id).size(), LimitRaiseCalls.Raise.adoptedLimits(
                new WorkLimitRaise.Numbers(3600, 5, 20, 7200, 2_000_000, 40))).statusCode(200);
        repairedOnTheThirdRun(id);
    }

    /** Under a ceiling that clamps the item, the raise writes a POLICY_CLAMPED before it; under its own profile it does not. */
    @ParameterizedTest @ValueSource(strings = {"autonomous-two-runs", "autonomous"})
    void checksLeftAreRepairedAfterMoreBuilds(String ceiling) throws Exception {
        saveCeiling(ceiling);
        String id = delivered(61, "autonomous-two-runs");
        mixed(id);
        LimitRaiseCalls.post(id, store.history(id).size(), LimitRaiseCalls.Raise.moreBuilds(1,
                new WorkLimitRaise.Numbers(3600, 3, 20, 7200, 2_000_000, 40))).statusCode(200);
        List<String> milestones = WorkItemTransitions.facts(store.history(id)).stream().map(WorkItemEvent::milestone).toList();
        int raise = milestones.indexOf("LIMITS_RAISED");
        assertEquals("autonomous".equals(ceiling), "POLICY_CLAMPED".equals(milestones.get(raise - 1)));
        repairedOnTheThirdRun(id);
    }

    private void repairedOnTheThirdRun(String id) throws Exception {
        observer.advance(id);
        assertEquals(HEAD, dispatchedFix().execution().baseCommit());
        assertEquals(3, store.load(id).progress().runs());
        assertEquals(1, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=? AND superseded", id));
    }
}
