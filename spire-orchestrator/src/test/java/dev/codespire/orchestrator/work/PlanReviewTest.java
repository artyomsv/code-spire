package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.contract.work.WorkProgress;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

import static dev.codespire.orchestrator.work.PlanRulesTest.*;
import static org.junit.jupiter.api.Assertions.*;

class PlanReviewTest {
    private static final WorkPolicyLimits LIMITS = new WorkPolicyLimits(3600, 6, 4, 7200, 10, 40,
            Set.of("private/**/config-?.toml"));

    @Test
    void checksEachFieldAndReportsEachStepAndPathOnce() {
        var steps = List.of(
                new WorkArtifacts.Step("one", "Edit (`.github/workflows/ci.yml`).",
                        "Also change .GitHub/Actions/setup/action.yml, then .github/workflows/ci.yml.",
                        "Check [./PRIVATE/config-a.toml]."),
                new WorkArtifacts.Step("two", "Read .github/README.md", "See private/config-xx.toml",
                        "Verify tools\\Jenkinsfile.release!"));
        assertEquals(List.of(new PlanReview.Finding(1, ".github/workflows/ci.yml"),
                        new PlanReview.Finding(1, ".GitHub/Actions/setup/action.yml"),
                        new PlanReview.Finding(1, "PRIVATE/config-a.toml"),
                        new PlanReview.Finding(2, "tools/Jenkinsfile.release")),
                PlanReview.inspect(steps, LIMITS, 0).findings());
    }

    // Mole review of PR artyomsv/code-spire#633: git reports the path without dot segments, so the plan is read that way too.
    @Test
    void dotSegmentsDoNotHideAProtectedPath() {
        var steps = List.of(new WorkArtifacts.Step("one", "Edit .github/./workflows/ci.yml and docs/../Jenkinsfile.",
                "Then `.//.github//workflows/release.yml`.", "Done."));
        assertEquals(List.of(new PlanReview.Finding(1, ".github/workflows/ci.yml"), new PlanReview.Finding(1, "Jenkinsfile"),
                        new PlanReview.Finding(1, ".github/workflows/release.yml")),
                PlanReview.inspect(steps, LIMITS, 0).findings());
    }

    @Test
    void aFilenameEndingInAPeriodIsTriedWhole() {
        var limits = new WorkPolicyLimits(3600, 6, 4, 7200, 10, 40, Set.of("config/release."));
        var steps = List.of(new WorkArtifacts.Step("one", "Edit config/release. before deploying", "Leave config/releases alone.", "Done."));
        assertEquals(List.of(new PlanReview.Finding(1, "config/release.")), PlanReview.inspect(steps, limits, 0).findings());
    }

    @Test
    void operatorActionsAndTheStepCapDoNotConsumeRetryCapacity() {
        ObjectNode root = (ObjectNode) plan(2, SPEC_SHA, steps(4));
        root.putArray("operatorActions").add("Change .github/workflows/ci.yml");
        var checked = PlanRules.check(root, SIX);
        assertTrue(checked.valid());
        var review = PlanReview.inspect(checked.steps(), LIMITS, 1);
        assertEquals(new PlanReview(4, 5, false, List.of()), review);
        String comment = WorkDraftComments.plan(checked, SPEC_SHA, UntrustedText.Markup.WIKI, review);
        assertFalse(comment.contains("No retry"));
        assertFalse(comment.contains("Protected paths"));
    }

    @Test
    void stepLimitStillRefusesFiveEvenWithSixBuildRuns() {
        var bound = new PlanRules.Bound(SIX.bindingVersion(), SPEC_SHA, WorkProgress.empty().planStepBound(LIMITS));
        assertEquals("plan_step_count", PlanRules.check(plan(2, SPEC_SHA, steps(5)), bound).detail());
    }
}
