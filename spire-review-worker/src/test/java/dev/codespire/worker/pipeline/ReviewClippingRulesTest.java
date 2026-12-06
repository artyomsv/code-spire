package dev.codespire.worker.pipeline;

import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingCategory;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import dev.codespire.llm.PromptSize;
import dev.codespire.llm.ReviewPromptBuilder;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** The API path's rule notes reach the result whether or not anything was cut (review quality increment 4a). */
class ReviewClippingRulesTest {

    private static final ReviewResult PARSED = new ReviewResult(List.of(), "TEST summary", ModelUsage.of("m", 1, 1));
    private static final List<String> NOTES = List.of("`.codespire.d/huge.md` was not read: TEST reason.");

    @Test
    void notesReachAResultWithNothingCut() {
        ReviewPromptBuilder.Built built = new ReviewPromptBuilder.Built(new Prompt("s", "u"), List.of(), Set.of(),
                PromptSize.WITHIN_DEFAULT, new ReviewPromptBuilder.Rules(NOTES, Set.of()));

        ReviewResult result = ReviewClipping.apply(PARSED, built, null);

        assertEquals(NOTES, result.ruleNotes());
        assertFalse(result.truncated(), "a note is not a cut");
    }

    /** The API path caps rule findings with the blocking files the prompt sent (4b). */
    @Test
    void ruleFindingsAreCappedByTheSentBlockingFiles() {
        ReviewPromptBuilder.Built built = new ReviewPromptBuilder.Built(new Prompt("s", "u"), List.of(), Set.of(),
                PromptSize.WITHIN_DEFAULT, new ReviewPromptBuilder.Rules(List.of(), Set.of(".codespire.d/secrets.md")));
        ReviewResult parsed = new ReviewResult(List.of(
                rule(".codespire.d/secrets.md"), rule(".codespire"), rule(null)), "TEST", ModelUsage.of("m", 1, 1));

        ReviewResult result = ReviewClipping.apply(parsed, built, null);

        assertEquals(List.of(Severity.MAJOR, Severity.MINOR, Severity.MINOR),
                result.findings().stream().map(Finding::severity).toList());
    }

    /** The API path caps repository agents' findings with the agents the prompt sent, failing closed (agents, §1). */
    @Test
    void agentFindingsAreCappedByTheSentAgents() {
        ReviewPromptBuilder.Built built = new ReviewPromptBuilder.Built(new Prompt("s", "u"), List.of(), Set.of(),
                PromptSize.WITHIN_DEFAULT, new ReviewPromptBuilder.Rules(List.of(), Set.of(), java.util.Map.of("db", false)));
        ReviewResult parsed = new ReviewResult(List.of(rule(null).withCategory(FindingCategory.CORRECTNESS)
                .withAgent("db"), rule(null).withCategory(FindingCategory.CORRECTNESS),
                rule(null).withCategory(FindingCategory.CORRECTNESS).withAgent("correctness")), "TEST",
                ModelUsage.of("m", 1, 1));

        ReviewResult result = ReviewClipping.apply(parsed, built, null);

        assertEquals(List.of(Severity.MINOR, Severity.MINOR, Severity.BLOCKER),
                result.findings().stream().map(Finding::severity).toList());
    }

    /** The Economy residual on the API path: any built-in tag passes the agent cap (operator decision 2026-12-05). */
    @Test
    void everyBuiltInTagPassesTheAgentCapOnTheApiPath() {
        ReviewPromptBuilder.Built built = new ReviewPromptBuilder.Built(new Prompt("s", "u"), List.of(), Set.of(),
                PromptSize.WITHIN_DEFAULT, new ReviewPromptBuilder.Rules(List.of(), Set.of(), java.util.Map.of("db", false)));
        List<Finding> forged = java.util.stream.Stream.of("security", "correctness", "rules", "tests")
                .map(tag -> rule(null).withCategory(FindingCategory.CORRECTNESS).withAgent(tag)).toList();

        ReviewResult result = ReviewClipping.apply(new ReviewResult(forged, "TEST", ModelUsage.of("m", 1, 1)), built, null);

        assertEquals(List.of(Severity.BLOCKER, Severity.BLOCKER, Severity.BLOCKER, Severity.BLOCKER),
                result.findings().stream().map(Finding::severity).toList());
    }

    /** A comma tag from the model fails closed on the API path (review of PR #501, security/H-1). */
    @Test
    void aCommaTagFailsClosedOnTheApiPath() {
        ReviewPromptBuilder.Built built = new ReviewPromptBuilder.Built(new Prompt("s", "u"), List.of(), Set.of(),
                PromptSize.WITHIN_DEFAULT, new ReviewPromptBuilder.Rules(List.of(), Set.of(),
                java.util.Map.of("db", true, "ok-agent", false)));
        List<Finding> tagged = java.util.stream.Stream.of("security,ok-agent", "unknown,db")
                .map(tag -> rule(null).withCategory(FindingCategory.CORRECTNESS).withAgent(tag)).toList();

        ReviewResult result = ReviewClipping.apply(new ReviewResult(tagged, "TEST", ModelUsage.of("m", 1, 1)), built, null);

        assertEquals(List.of(Severity.MINOR, Severity.MINOR),
                result.findings().stream().map(Finding::severity).toList());
    }

    private static Finding rule(String file) {
        return new Finding("src/A.java", new LineRange(3, 3), Severity.BLOCKER, FindingCategory.RULES, "TEST", null,
                file, "TEST scenario");
    }

    /** A MINOR or higher finding with no failure scenario is left out and counted; INFO and NIT need none (7a). */
    @Test
    void aFindingWithNoFailureScenarioIsLeftOutAndCounted() {
        ReviewPromptBuilder.Built built = new ReviewPromptBuilder.Built(new Prompt("s", "u"), List.of(), Set.of(),
                PromptSize.WITHIN_DEFAULT, ReviewPromptBuilder.Rules.NONE);
        ReviewResult parsed = new ReviewResult(List.of(
                plain(Severity.MAJOR, "TEST proven", "TEST a null id reaches line 3"),
                plain(Severity.BLOCKER, "TEST unproven", null),
                plain(Severity.MINOR, "TEST blank", "  "),
                plain(Severity.INFO, "TEST info", null),
                plain(Severity.NIT, "TEST nit", null)), "TEST", ModelUsage.of("m", 1, 1));

        ReviewResult result = ReviewClipping.apply(parsed, built, null);

        assertEquals(List.of("TEST proven", "TEST info", "TEST nit"),
                result.findings().stream().map(Finding::message).toList());
        assertEquals(2, result.unprovenDropped());
    }

    private static Finding plain(Severity severity, String message, String scenario) {
        return new Finding("src/A.java", new LineRange(3, 3), severity, FindingCategory.CORRECTNESS, message, null,
                null, scenario);
    }

    /** The inputs the review could not read reach the result beside the rule notes (6a). */
    @Test
    void inputNotesReachTheResult() {
        List<String> inputs = List.of("The code scanning alerts were not read: TEST reason.");
        ReviewPromptBuilder.Built built = new ReviewPromptBuilder.Built(new Prompt("s", "u"), List.of(), Set.of(),
                PromptSize.WITHIN_DEFAULT, new ReviewPromptBuilder.Rules(NOTES, Set.of()), inputs);

        ReviewResult result = ReviewClipping.apply(PARSED, built, null);

        assertEquals(inputs, result.inputNotes());
        assertEquals(NOTES, result.ruleNotes());
    }

    @Test
    void notesReachAResultWhoseRulesWereCut() {
        ReviewPromptBuilder.Built built = new ReviewPromptBuilder.Built(new Prompt("s", "u"), List.of(),
                Set.of("rules"), PromptSize.WITHIN_DEFAULT, new ReviewPromptBuilder.Rules(NOTES, Set.of()));

        ReviewResult result = ReviewClipping.apply(PARSED, built, null);

        assertEquals(NOTES, result.ruleNotes());
        assertEquals(List.of("rules"), result.clippedInputs());
    }
}
