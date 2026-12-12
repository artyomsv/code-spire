package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.review.ReviewRound;
import dev.codespire.orchestrator.llm.ReviewRuns;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import dev.codespire.orchestrator.repository.RepositoryRegistry;
import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.OptionalInt;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The round of a review and the repository's threshold (round-aware re-review, spec §1 and §3). Every collaborator is a
 * fake that overrides each method this path reaches: each real one opens a database (CLAUDE.md, saga fakes).
 */
class ReviewRoundsTest {

    private static final String REVIEW = "review::TEST-WS/TEST-REPO#7";
    private static final UUID REPOSITORY = UUID.fromString("00000000-0000-0000-0000-000000000134");

    private static ReviewRounds rounds(Optional<UUID> repository, OptionalInt posted, OptionalInt threshold) {
        ReviewProjection projection = new ReviewProjection() {
            @Override
            public Optional<UUID> repositoryIdOf(String reviewId) {
                return repository;
            }
        };
        ReviewRuns runs = new ReviewRuns() {
            @Override
            public OptionalInt postedReviews(String reviewId) {
                return posted;
            }
        };
        RepositoryRegistry repositories = new RepositoryRegistry() {
            @Override
            public OptionalInt majorBlocksFromRound(UUID repositoryId) {
                return threshold;
            }
        };
        return new ReviewRounds(runs, projection, repositories);
    }

    /** Slice 4: a production reader carries the deployment's round limit, so round 8 is LIMIT at a limit of 8. */
    @Test
    void theRoundCarriesTheLimit() {
        dev.codespire.orchestrator.settings.ReviewRoundLimit eight = new dev.codespire.orchestrator.settings.ReviewRoundLimit() {
            @Override
            public int current() {
                return 8;
            }
        };
        Optional<ReviewRound> round = rounds(Optional.of(REPOSITORY), OptionalInt.of(7), OptionalInt.of(3))
                .limitedBy(eight).of(REVIEW);

        assertEquals(Optional.of(new ReviewRound(8, 3, 8)), round);
        assertEquals(ReviewRound.Mode.LIMIT, round.orElseThrow().mode());
    }

    /** Slice 4: a reset whose run never posted (the count since the reset is 0) is round 1 for both readers. */
    @Test
    void aResetWhoseRunNeverPostedIsStillRoundOne() {
        ReviewRounds rounds = rounds(Optional.of(REPOSITORY), OptionalInt.of(0), OptionalInt.of(3));

        assertEquals(1, rounds.of(REVIEW).orElseThrow().number());
        assertEquals(ReviewRound.Mode.FULL, rounds.of(REVIEW).orElseThrow().mode());
        assertEquals(1, rounds.lastPosted(REVIEW).orElseThrow().number());
    }

    @Test
    void threePostedReviewsMakeRoundFour() {
        assertEquals(Optional.of(new ReviewRound(4, 3, ReviewRound.NO_LIMIT)),
                rounds(Optional.of(REPOSITORY), OptionalInt.of(3), OptionalInt.of(3)).of(REVIEW));
    }

    @Test
    void theLastPostedRoundIsTheCount() {
        assertEquals(Optional.of(new ReviewRound(3, 3, ReviewRound.NO_LIMIT)),
                rounds(Optional.of(REPOSITORY), OptionalInt.of(3), OptionalInt.of(3)).lastPosted(REVIEW));
    }

    @Test
    void nothingPostedYetIsRoundOneForBoth() {
        ReviewRounds rounds = rounds(Optional.of(REPOSITORY), OptionalInt.of(0), OptionalInt.of(3));
        assertEquals(Optional.of(new ReviewRound(1, 3, ReviewRound.NO_LIMIT)), rounds.of(REVIEW));
        assertEquals(Optional.of(new ReviewRound(1, 3, ReviewRound.NO_LIMIT)), rounds.lastPosted(REVIEW));
    }

    /** Review Focus 3: an unread count is no round, never round 1. */
    @Test
    void anUnreadableCountIsNoRound() {
        assertEquals(Optional.empty(), rounds(Optional.of(REPOSITORY), OptionalInt.empty(), OptionalInt.of(3)).of(REVIEW));
    }

    @Test
    void anUnknownRepositoryIsNoRound() {
        assertEquals(Optional.empty(), rounds(Optional.empty(), OptionalInt.of(3), OptionalInt.of(3)).of(REVIEW));
        assertEquals(Optional.empty(), rounds(Optional.of(REPOSITORY), OptionalInt.of(3), OptionalInt.empty()).of(REVIEW));
    }

    /** Review of PR #531: a threshold read that fails is no round, and never fails the review. */
    @Test
    void aFailedThresholdReadIsNoRound() {
        ReviewProjection projection = new ReviewProjection() {
            @Override
            public Optional<UUID> repositoryIdOf(String reviewId) {
                return Optional.of(REPOSITORY);
            }
        };
        ReviewRuns runs = new ReviewRuns() {
            @Override
            public OptionalInt postedReviews(String reviewId) {
                return OptionalInt.of(3);
            }
        };
        RepositoryRegistry repositories = new RepositoryRegistry() {
            @Override
            public OptionalInt majorBlocksFromRound(UUID repositoryId) {
                throw new IllegalStateException("TEST statement timeout");
            }
        };
        assertEquals(Optional.empty(), new ReviewRounds(runs, projection, repositories).of(REVIEW));
    }

    /** Review of PR #531: a repository read that fails is no round either; it never stops a review. */
    @Test
    void aFailedRepositoryReadIsNoRound() {
        ReviewProjection projection = new ReviewProjection() {
            @Override
            public Optional<UUID> repositoryIdOf(String reviewId) {
                throw new IllegalStateException("TEST statement timeout");
            }
        };
        assertEquals(Optional.empty(), new ReviewRounds(new ReviewRuns(), projection, new RepositoryRegistry()).of(REVIEW));
    }

    @Test
    void neverKeepsTheDeltaMode() {
        Optional<ReviewRound> round = rounds(Optional.of(REPOSITORY), OptionalInt.of(3), OptionalInt.of(0)).of(REVIEW);
        assertEquals(ReviewRound.Mode.DELTA, round.orElseThrow().mode());
    }

    @Test
    void theLevelIsRaisedOnlyFromTheThreshold() {
        assertEquals(BlockApprovalAt.MAJOR,
                ReviewRounds.effectiveLevel(BlockApprovalAt.MINOR, Optional.of(new ReviewRound(3, 3, ReviewRound.NO_LIMIT))));
        assertEquals(BlockApprovalAt.MINOR,
                ReviewRounds.effectiveLevel(BlockApprovalAt.MINOR, Optional.of(new ReviewRound(2, 3, ReviewRound.NO_LIMIT))));
        assertEquals(BlockApprovalAt.MINOR, ReviewRounds.effectiveLevel(BlockApprovalAt.MINOR, Optional.empty()));
        assertEquals(BlockApprovalAt.BLOCKER,
                ReviewRounds.effectiveLevel(BlockApprovalAt.BLOCKER, Optional.of(new ReviewRound(4, 3, ReviewRound.NO_LIMIT))));
    }
}
