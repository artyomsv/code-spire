package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.review.ReviewRound;
import dev.codespire.orchestrator.llm.ReviewRuns;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import dev.codespire.orchestrator.repository.RepositoryRegistry;

import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

/**
 * Which round of a pull request's review this is, and the repository's "Only Major and above block from round"
 * (round-aware re-review, spec §1 and §3). Built from its readers' own collaborators, as {@link ReviewPostSettings}
 * is, so the sagas' hand-written test fakes reach it unchanged. Every answer is empty when it cannot be read: the
 * review then keeps today's rule, never a guessed round.
 */
public final class ReviewRounds {

    private static final org.jboss.logging.Logger LOG = org.jboss.logging.Logger.getLogger(ReviewRounds.class);

    private final ReviewRuns runs;
    private final ReviewProjection projection;
    private final RepositoryRegistry repositories;

    public ReviewRounds(ReviewRuns runs, ReviewProjection projection, RepositoryRegistry repositories) {
        this.runs = runs;
        this.projection = projection;
        this.repositories = repositories;
    }

    /** The round a review being made now belongs to: one more than the reviews already posted. */
    public Optional<ReviewRound> of(String reviewId) {
        return round(reviewId, 1);
    }

    /** The round of the last posted review, for a reader that runs after it was posted (the land gate, the page). */
    public Optional<ReviewRound> lastPosted(String reviewId) {
        return round(reviewId, 0);
    }

    /** The level that blocks in {@code round}: Major when only Major and above block, else the repository's own. */
    public static BlockApprovalAt effectiveLevel(BlockApprovalAt repositoryLevel, Optional<ReviewRound> round) {
        return repositoryLevel.in(round.orElse(null));
    }

    private Optional<ReviewRound> round(String reviewId, int added) {
        try {
            return read(reviewId, added);
        } catch (RuntimeException unreadable) { // a read that failed is no round; it never stops a review
            LOG.errorf("Could not read the round of %s (%s) -- reviewing it without a round", reviewId,
                    unreadable.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    private Optional<ReviewRound> read(String reviewId, int added) {
        // The repository first: an unknown one reads nothing more (and its test fakes need no round reader).
        Optional<UUID> repositoryId = projection.repositoryIdOf(reviewId);
        if (repositoryId.isEmpty()) {
            return Optional.empty();
        }
        OptionalInt posted = runs.postedReviews(reviewId);
        if (posted.isEmpty()) {
            return Optional.empty();
        }
        OptionalInt threshold = repositories.majorBlocksFromRound(repositoryId.orElseThrow());
        if (threshold.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new ReviewRound(Math.max(1, posted.getAsInt() + added), threshold.getAsInt(), ReviewRound.NO_LIMIT));
    }
}
