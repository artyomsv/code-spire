package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.llm.ReviewPromptBuilder;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * What was cut from a review's two calls, carried onto its result (review input limit design, 2026-11-26), so a partial
 * review is marked on the dashboard, says in the posted summary what the model did not see, and is never posted as an
 * approval when the diff was cut (the orchestrator holds it, PR 456; a cut context alone does not, context cut design
 * 2026-11-27).
 */
final class ReviewClipping {

    private ReviewClipping() {
    }

    /** Every finding of a separate agent run carries the agent's name, set in code rather than read from the model. */
    static ReviewResult tagged(ReviewResult result, String agent) {
        if (result.findings() == null || result.findings().isEmpty()) {
            return result;
        }
        List<Finding> tagged = result.findings().stream().map(finding -> finding.withAgent(agent)).toList();
        return result.withFindings(tagged);
    }

    /** The parsed result, marked partial and naming what was cut when the review or its reconcile was clipped. */
    static ReviewResult apply(ReviewResult result, ReviewPromptBuilder.Built review,
                              ReconcileCall.ReconcileOutcome reconcile) {
        // Then a finding with no failure scenario is left out (7a).
        ReviewResult parsed = UnprovenFindings.dropped(capped(result, review));
        boolean reconcileClipped = reconcile != null && reconcile.truncated();
        if (!review.truncated() && !reconcileClipped) {
            return parsed;
        }
        Set<String> omitted = new LinkedHashSet<>(review.omittedFiles());
        Set<String> clipped = new LinkedHashSet<>(review.clippedInputs());
        if (reconcileClipped) {
            omitted.addAll(reconcile.omittedFiles());
            clipped.addAll(reconcileInputs(reconcile));
        }
        return parsed.withTruncated(true).withOmittedFiles(List.copyOf(omitted))
                .withClippedInputs(List.copyOf(clipped));
    }

    /**
     * A merged result of separate agents with what its reconcile cut (review agents, increment 2): the reconcile ran once,
     * in the lead command, so its clipping reaches the posted note and the approval hold here, as a review call's does.
     */
    static ReviewResult withReconcile(ReviewResult result, ReconcileCall.ReconcileOutcome reconcile) {
        if (reconcile == null || !reconcile.truncated()) {
            return result;
        }
        Set<String> omitted = new LinkedHashSet<>(result.omittedFiles());
        omitted.addAll(reconcile.omittedFiles());
        Set<String> clipped = new LinkedHashSet<>(result.clippedInputs());
        clipped.addAll(reconcileInputs(reconcile));
        return result.withTruncated(true).withOmittedFiles(List.copyOf(omitted)).withClippedInputs(List.copyOf(clipped));
    }

    /**
     * One separate review agent's answer (review agents, increment 2): noted, capped and marked partial as a review
     * call's is, without the 7a rule and the scope bound, which run once on the merged list.
     */
    static ReviewResult forAgent(ReviewResult result, ReviewPromptBuilder.Built review) {
        ReviewResult capped = capped(result, review);
        if (!review.truncated()) {
            return capped;
        }
        return capped.withTruncated(true).withOmittedFiles(review.omittedFiles())
                .withClippedInputs(List.copyOf(review.clippedInputs()));
    }

    /** The notes a review must carry, then the rule cap and the agent cap. */
    private static ReviewResult capped(ReviewResult result, ReviewPromptBuilder.Built review) {
        // The rule files the review must name (not sent, not delivered, unreadable header), cut or not (4a).
        ReviewResult ruled = review.ruleNotes().isEmpty() ? result : result.withRuleNotes(review.ruleNotes());
        // The inputs that could not be read (CI checks, a log, scanning alerts), named in the summary (6a).
        ReviewResult noted = review.inputNotes().isEmpty() ? ruled : ruled.withInputNotes(review.inputNotes());
        // A rule finding is capped here, before the scope bound keeps MAJOR and above anywhere (4b), then a
        // repository agent's (review agents, spec §1).
        return AgentSeverityCap.apply(RuleSeverityCap.apply(noted, review.blockingRules()), review.agents());
    }

    /**
     * What the reconcile cut. A blob replayed from before the inputs were named says only that something was cut, and
     * its omitted files say whether that was the diff; with none, the cut is read as the diff, the worst case.
     */
    private static List<String> reconcileInputs(ReconcileCall.ReconcileOutcome reconcile) {
        if (!reconcile.clippedInputs().isEmpty()) {
            return reconcile.clippedInputs();
        }
        return List.of(ReviewResult.DIFF_INPUT);
    }
}
