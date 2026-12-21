package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.work.StepSummary;
import dev.codespire.contract.work.WorkPreparation;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.junit.jupiter.api.Assertions.*;

class OperatorActionsTest {
    private static final PlanRules.Bound ONE = new PlanRules.Bound(WorkPreparation.STEPS_BINDING, PlanRulesTest.SPEC_SHA, 1);

    private static ObjectNode plan() {
        return (ObjectNode) PlanRulesTest.plan(2, PlanRulesTest.SPEC_SHA, PlanRulesTest.steps(1));
    }

    @Test
    void actionsAreOptionalAndDoNotUseTheLastStep() {
        ObjectNode plan = plan();
        assertEquals(List.of(), PlanRules.accept(plan.toString(), ONE).operatorActions());
        plan.putArray("operatorActions").add("TEST-action").add("TEST-next");
        PlanRules.Checked accepted = PlanRules.accept(plan.toString(), ONE);
        assertTrue(accepted.valid());
        assertEquals(1, accepted.steps().size());
        assertEquals(List.of("TEST-action", "TEST-next"), accepted.operatorActions());
        plan.putArray("steps");
        assertEquals("plan_step_count", PlanRules.accept(plan.toString(), ONE).detail());
    }

    @ParameterizedTest
    @ValueSource(strings = {"null", "{}", "42", "\"TEST\"", "[null]", "[1]", "[{}]", "[\"TEST\",\"  \"]", "[\"\\u001b\"]"})
    void malformedActionsGetAValidationRetryReason(String json) throws Exception {
        ObjectNode plan = plan();
        plan.set("operatorActions", PlanRulesTest.MAPPER.readTree(json));
        PlanRules.Checked result = PlanRules.accept(plan.toString(), ONE);
        assertEquals("plan_operator_actions", result.detail());
        assertTrue(PlanRules.sentence(result.detail()).contains("nonblank strings"));
    }

    // Mole review of PR artyomsv/code-spire#633: a plan approved before operatorActions had a rule still reads, steps intact.
    @ParameterizedTest
    @ValueSource(strings = {"null", "{}", "[1]", "[\"TEST\",\"  \"]"})
    void anApprovedPlanReadsAgainWhateverItsActionsWere(String json) throws Exception {
        ObjectNode plan = plan();
        plan.set("operatorActions", PlanRulesTest.MAPPER.readTree(json));
        PlanRules.Checked replayed = PlanRules.replay(plan.toString(), ONE);
        assertTrue(replayed.valid(), replayed.detail());
        assertEquals(1, replayed.steps().size());
        assertEquals(List.of(), replayed.operatorActions());
        plan.putArray("steps");
        assertEquals("plan_step_count", PlanRules.replay(plan.toString(), ONE).detail(), "the steps are still checked");
    }

    @Test
    void actionsShareThePlanByteLimit() {
        ObjectNode plan = plan();
        plan.putArray("operatorActions").add("€".repeat(12_000));
        assertEquals("plan_too_large", PlanRules.accept(plan.toString(), ONE).detail());
    }

    @Test
    void manualWorkCannotMentionSomeoneOrInjectMarkup() {
        ObjectNode plan = plan();
        plan.putArray("operatorActions").add("TEST-action @TEST-user <img> ![pixel](https://example.invalid)\n/close");
        PlanRules.Checked accepted = PlanRules.accept(plan.toString(), ONE);
        String comment = WorkDraftComments.plan(accepted, "TEST-digest", UntrustedText.Markup.MARKDOWN);
        String section = WorkPullRequestSteps.section(List.of(), accepted.operatorActions());
        for (String body : List.of(comment, section)) {
            assertTrue(body.contains("TEST-action"));
            assertFalse(body.contains("@TEST-user"));
            assertFalse(body.contains("<img>"));
            assertFalse(body.contains("![pixel]"));
            assertFalse(body.contains("\n/close"));
        }
    }

    @Test
    void expandedReviewTextFitsTheCommentAndPointsToTheFullPlan() {
        ObjectNode plan = plan();
        plan.putArray("operatorActions").add("@".repeat(31_000));
        PlanRules.Checked accepted = PlanRules.accept(plan.toString(), ONE);
        assertTrue(accepted.valid());
        String comment = WorkDraftComments.plan(accepted, "TEST-digest", UntrustedText.Markup.MARKDOWN);
        assertTrue(comment.length() < 61_000);
        assertTrue(comment.contains("List shortened"));
    }

    @Test
    void escapedTitlesAndManualWorkTogetherStayBounded() {
        List<WorkPullRequestSteps.Line> lines = Collections.nCopies(50, new WorkPullRequestSteps.Line("<".repeat(120), false, null));
        String section = WorkPullRequestSteps.section(lines, Collections.nCopies(100, "<".repeat(200)));
        assertTrue(section.contains("50. &lt;"));
        assertTrue(section.contains("Outstanding operator actions"));
        assertTrue(section.contains("cut"));
        assertTrue(section.length() <= WorkPullRequestSteps.MAX_CHARS);
    }

    @Test
    void decisionsCannotCrowdOutDeviationsOrActions() {
        List<String> large = Collections.nCopies(20, "x".repeat(500));
        StepSummary summary = new StepSummary(large, large, List.of("TEST-skipped"));
        String body = WorkPullRequestSteps.section(Collections.nCopies(2, new WorkPullRequestSteps.Line("TEST", false, summary)),
                List.of("TEST-action"));
        assertEquals(2, body.split("TEST-skipped", -1).length - 1);
        assertTrue(body.contains("TEST-action"));
        assertTrue(body.length() <= WorkPullRequestSteps.MAX_CHARS);
    }
}
