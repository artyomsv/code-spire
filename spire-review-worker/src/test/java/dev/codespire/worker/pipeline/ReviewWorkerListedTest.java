package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The new findings a re-review bound did not post are drawn on the posted body right after the summary's note, from
 * {@link ReviewResult#listed()}, so the orchestrator's learned preferences can hide one first (artyomsv/code-spire#529).
 */
class ReviewWorkerListedTest extends ReviewWorkerInputLimitFixture {

    private static final String NOTE = "TEST summary\n\n> **Note:** 1 new finding below Major was not posted. It is "
            + "listed here so it can be fixed in this round:";

    @Test
    void theListedFindingsFollowTheNoteOnThePostedBody() {
        ReviewResult review = new ReviewResult(List.of(), NOTE, ModelUsage.of("m", 1, 1)).withListed(List.of(
                new Finding("src/TEST-A.java", new LineRange(4, 4), Severity.MINOR, "TEST message", null)));

        worker.postComments(new PostComments(REVIEW_ID, REPO, 9, COMMIT, review, null));

        assertTrue(sink.summaryBody.contains(NOTE + "\n> - `src/TEST-A.java:4` (Minor): TEST message\n"),
                sink.summaryBody);
    }

    /** A result with nothing listed posts its summary as before: a stored older result keeps its list in the text. */
    @Test
    void aResultWithNothingListedPostsItsSummaryAlone() {
        worker.postComments(new PostComments(REVIEW_ID, REPO, 9, COMMIT,
                new ReviewResult(List.of(), NOTE, ModelUsage.of("m", 1, 1)), null));

        assertTrue(sink.summaryBody.contains(NOTE + "\n"), sink.summaryBody);
        assertFalse(sink.summaryBody.contains("> - "), sink.summaryBody);
    }
}
