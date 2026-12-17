package dev.codespire.worker.pipeline;

import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.llm.ModelParams;
import dev.codespire.contract.llm.Prompt;
import dev.codespire.contract.port.LlmProvider;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.llm.DiffBudget;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The API path's re-review scope bound (review quality increment 3): a later review with no open prior findings runs
 * a plain REVIEW, and that is the round that widens, so the bound applies to it.
 */
class ReviewWorkerScopeBoundTest extends ReviewWorkerInputLimitFixture {

    /** The model reports two MINOR findings in src/A.java: line 2 (changed since the prior head) and line 3 (not). */
    private static final String ANSWER = """
            {"summary":"TEST summary","findings":[
              {"path":"src/A.java","line":2,"endLine":2,"severity":"MINOR","message":"TEST on a changed line","scenario":"TEST scenario"},
              {"path":"src/A.java","line":3,"endLine":3,"severity":"MINOR","message":"TEST on an unchanged line","scenario":"TEST scenario"}]}
            """;

    private static final ReviewRound LATE = new ReviewRound(4, 3, ReviewRound.NEVER);

    private static final PriorRun NOTHING_OPEN = new PriorRun("aaa1111111111111111111111111111111111111", null,
            List.of());

    /** What the model answers; a test may replace it before the review runs. */
    private String answer = ANSWER;

    @BeforeEach
    void answerWithTwoFindings() {
        worker.llm = llm(new LlmProvider() {
            @Override
            public String id() {
                return "test-llm";
            }

            @Override
            public CompletionStage<Completion> complete(Prompt prompt, ModelParams params) {
                return CompletableFuture.completedFuture(new Completion(answer, ModelUsage.of("m", 1, 1)));
            }
        }, DiffBudget.Limits.UNKNOWN);
        compareDiff = """
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -1,2 +1,3 @@
                 TEST line 0
                +TEST line 1
                 TEST line 2
                """;
    }

    @Test
    void aReReviewWithNothingOpenDropsANewMinorOnAnUnchangedLine() {
        worker.generateReview(followUp(NOTHING_OPEN));

        ReviewResult result = lastReviewGenerated().result();
        assertEquals(List.of(2), result.findings().stream().map(f -> f.range().startLine()).toList());
        assertTrue(result.summary().contains("1 new finding was not posted"), result.summary());
    }

    /** A line merged in from the target branch is in the compare but not in the pull request's own diff (spec §2). */
    @Test
    void aCompareLineOutsideThePullRequestIsNotDelta() {
        diffText = compareDiff; // the pull request itself adds only line 2
        compareDiff = """
                diff --git a/src/A.java b/src/A.java
                --- a/src/A.java
                +++ b/src/A.java
                @@ -1,1 +1,3 @@
                 TEST line 0
                +TEST line 1
                +TEST line 2
                """;

        worker.generateReview(followUp(NOTHING_OPEN));

        ReviewResult result = lastReviewGenerated().result();
        assertEquals(List.of(2), result.findings().stream().map(f -> f.range().startLine()).toList());
        assertEquals(List.of(3), result.deferred().stream().map(f -> f.range().startLine()).toList());
    }

    /** From the round threshold a new Major off the changed lines is kept for later, not posted. */
    @Test
    void aLateRoundDefersAMajorOffTheChangedLines() {
        answer = """
                {"summary":"TEST summary","findings":[
                  {"path":"src/A.java","line":3,"endLine":3,"severity":"MAJOR","message":"TEST off the delta","scenario":"TEST scenario"}]}
                """;

        worker.generateReview(followUp(NOTHING_OPEN.withComplete(true)).withReviewRound(LATE));

        ReviewResult result = lastReviewGenerated().result();
        assertEquals(List.of(), result.findings());
        assertEquals(List.of(3), result.deferred().stream().map(f -> f.range().startLine()).toList());
        assertTrue(result.summary().contains("1 new finding was not posted"), result.summary());
    }

    /**
     * The last review did not read the whole change (degraded, or files left out): what it missed is new now, so a Major
     * is posted on any line, also on a Re-run of the same head.
     */
    @Test
    void aMajorIsPostedAnywhereAfterAnIncompleteReview() {
        answer = """
                {"summary":"TEST summary","findings":[
                  {"path":"src/A.java","line":3,"endLine":3,"severity":"MAJOR","message":"TEST off the delta","scenario":"TEST scenario"},
                  {"path":"src/A.java","line":2,"endLine":2,"severity":"MINOR","message":"TEST minor","scenario":"TEST scenario"}]}
                """;

        worker.generateReview(followUp(NOTHING_OPEN).withReviewRound(LATE));

        assertEquals(List.of(3), lastReviewGenerated().result().findings().stream()
                .map(f -> f.range().startLine()).toList(), "the Minor still waits: the severity rule holds");
    }

    @Test
    void aFirstReviewIsNotBounded() {
        worker.generateReview(firstReview());

        assertEquals(2, lastReviewGenerated().result().findings().size());
    }

    @Test
    void aPriorHeadThatCannotBeComparedKeepsEveryFindingAndSaysSo() {
        compareDiff = null;

        worker.generateReview(followUp(NOTHING_OPEN));

        ReviewResult result = lastReviewGenerated().result();
        assertEquals(2, result.findings().size());
        assertTrue(result.summary().contains("could not be compared"), result.summary());
    }

    /**
     * Review of PR #531: the stored result holds the bound against one prior head. The same commit after another prior
     * head (a force push back to it) is a new call, never that stored result.
     */
    @Test
    void anotherPriorHeadDoesNotReuseTheStoredResult() {
        worker.generateReview(followUp(NOTHING_OPEN));
        emitted.clear();
        compareDiff = null; // the new baseline cannot be compared: nothing may be dropped

        worker.generateReview(followUp(new PriorRun("bbb2222222222222222222222222222222222222", null, List.of())));

        assertEquals(2, lastReviewGenerated().result().findings().size(),
                "a new call bounded against the new prior head, not the stored result");
    }

    @Test
    void theStoredResultIsTheBoundedOne() {
        worker.generateReview(followUp(NOTHING_OPEN));
        emitted.clear();

        worker.generateReview(followUp(NOTHING_OPEN)); // a redelivery re-emits what was stored

        List<Finding> findings = lastReviewGenerated().result().findings();
        assertEquals(1, findings.size(), "the redelivery re-emits the bounded result, never the raw answer");
    }
}
