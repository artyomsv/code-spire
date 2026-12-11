package dev.codespire.orchestrator.readmodel;

import dev.codespire.contract.review.ReviewResult;

/**
 * Whether the last posted review read the whole change (round-aware re-review, slice 2, V136): only then may the next
 * round read just the change since its head. Kept apart from {@link ReviewProjection}, which already holds more than a
 * reader can.
 */
final class ReviewCompleteness {

    /**
     * The columns {@link ReviewProjection#recordOutcome} writes for {@code result}: its own flag (a literal from
     * {@link #readWholeChange}, never input), and the forge's diff of this commit must be whole too ({@code
     * diff_truncated} from {@code DiffFetched}; a forge cut, such as GitLab's overflow, never names the files it left
     * out, so it is never in the result); the outcome is tied to the run that wrote it.
     */
    static String outcomeColumns(ReviewResult result) {
        return "outcome_complete = COALESCE(" + (readWholeChange(result) ? "TRUE" : "FALSE")
                + " AND diff_commit = commit_sha AND NOT COALESCE(diff_truncated, TRUE), FALSE), "
                + "outcome_run_token = run_token";
    }

    /**
     * The column {@link ReviewProjection#recordPosted} writes, with the posting run's token as the one parameter:
     * complete only when that run is the run whose outcome is stored, so a late post of an earlier run of the same head
     * never lends its baseline the newer outcome's flag (review of PR #535). A missing token compares as NULL, which
     * COALESCE turns into FALSE for the NOT NULL column.
     */
    static final String POSTED_COLUMN = "posted_complete = COALESCE(outcome_complete AND outcome_run_token = ?, FALSE)";

    private ReviewCompleteness() {
    }

    /**
     * Whether a result read the whole change: not degraded, no changed line it may not have seen
     * ({@link ReviewResult#diffNotWhole}), and no review agent that failed to answer.
     */
    static boolean readWholeChange(ReviewResult result) {
        return !result.degraded() && !result.diffNotWhole() && result.failedAgents().isEmpty();
    }
}
