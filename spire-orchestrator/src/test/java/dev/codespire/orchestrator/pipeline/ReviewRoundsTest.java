package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.review.ReviewRound;
import dev.codespire.orchestrator.llm.ReviewRuns;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.repository.RepositoryRegistry;
import dev.codespire.orchestrator.repository.SeverityLadder;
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

    /** A Major threshold alone, as the round-aware re-review had it. */
    private static Optional<SeverityLadder> ladder(int majorBlocksFrom) {
        return Optional.of(new SeverityLadder(majorBlocksFrom, ReviewRound.NEVER, false));
    }

    private static ReviewRounds rounds(Optional<UUID> repository, OptionalInt posted,
                                       Optional<SeverityLadder> ladder) {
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
            public Optional<SeverityLadder> ladderOf(UUID repositoryId) {
                return ladder;
            }
        };
        return new ReviewRounds(runs, projection, repositories);
    }

    /** Slice 4: a reset whose run never posted (the count since the reset is 0) is round 1 for both readers. */
    @Test
    void aResetWhoseRunNeverPostedIsStillRoundOne() {
        ReviewRounds rounds = rounds(Optional.of(REPOSITORY), OptionalInt.of(0), ladder(3));

        assertEquals(1, rounds.of(REVIEW).orElseThrow().number());
        assertEquals(ReviewRound.Mode.FULL, rounds.of(REVIEW).orElseThrow().mode());
        assertEquals(1, rounds.lastPosted(REVIEW).orElseThrow().number());
    }

    @Test
    void threePostedReviewsMakeRoundFour() {
        assertEquals(Optional.of(new ReviewRound(4, 3, ReviewRound.NEVER)),
                rounds(Optional.of(REPOSITORY), OptionalInt.of(3), ladder(3)).of(REVIEW));
    }

    @Test
    void theLastPostedRoundIsTheCount() {
        assertEquals(Optional.of(new ReviewRound(3, 3, ReviewRound.NEVER)),
                rounds(Optional.of(REPOSITORY), OptionalInt.of(3), ladder(3)).lastPosted(REVIEW));
    }

    @Test
    void nothingPostedYetIsRoundOneForBoth() {
        ReviewRounds rounds = rounds(Optional.of(REPOSITORY), OptionalInt.of(0), ladder(3));
        assertEquals(Optional.of(new ReviewRound(1, 3, ReviewRound.NEVER)), rounds.of(REVIEW));
        assertEquals(Optional.of(new ReviewRound(1, 3, ReviewRound.NEVER)), rounds.lastPosted(REVIEW));
    }

    /** Review Focus 3: an unread count is no round, never round 1. */
    @Test
    void anUnreadableCountIsNoRound() {
        assertEquals(Optional.empty(), rounds(Optional.of(REPOSITORY), OptionalInt.empty(), ladder(3)).of(REVIEW));
    }

    @Test
    void anUnknownRepositoryIsNoRound() {
        assertEquals(Optional.empty(), rounds(Optional.empty(), OptionalInt.of(3), ladder(3)).of(REVIEW));
        assertEquals(Optional.empty(), rounds(Optional.of(REPOSITORY), OptionalInt.of(3), Optional.empty()).of(REVIEW));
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
            public Optional<SeverityLadder> ladderOf(UUID repositoryId) {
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
        Optional<ReviewRound> round = rounds(Optional.of(REPOSITORY), OptionalInt.of(3), ladder(0)).of(REVIEW);
        assertEquals(ReviewRound.Mode.DELTA, round.orElseThrow().mode());
    }

    /** Severity ladder: the round carries the repository's whole ladder. */
    @Test
    void theRoundCarriesTheLadder() {
        Optional<ReviewRound> round = rounds(Optional.of(REPOSITORY), OptionalInt.of(3),
                Optional.of(new SeverityLadder(2, 4, true))).of(REVIEW);

        assertEquals(Optional.of(new ReviewRound(4, 2, 4, true)), round);
        assertEquals(ReviewRound.Mode.BLOCKERS_ONLY, round.orElseThrow().mode());
    }
}
