package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewVerdict;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.OptionalInt;

import static dev.codespire.orchestrator.pipeline.ResultSagaVerdictFixture.COMMIT;
import static dev.codespire.orchestrator.pipeline.ResultSagaVerdictFixture.REVIEW_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The round limit's verdict (round-aware re-review slice 4, spec §6): a round that held back a new Major or above, or
 * any round at the limit once it has held the pull request, posts a Comment with {@code round_limit}; the saga marks
 * the pull request before the post is sent. The repository blocks at Blocker (the fixture's default level), so the
 * round is read for the limit alone.
 */
class ResultSagaRoundLimitTest {

    private final ResultSagaVerdictFixture fx = new ResultSagaVerdictFixture();

    /** Round 8 at a limit of 8: seven reviews were posted before it. */
    private void atTheLimit() {
        fx.roundLimit.limit = 8;
        fx.posted = OptionalInt.of(7);
    }

    private static ReviewGenerated generated(int limitHeld) {
        return new ReviewGenerated(REVIEW_ID, 412L, COMMIT,
                new ReviewResult(List.of(), "s", ModelUsage.of(null, 0, 0)).withLimitHeld(limitHeld));
    }

    private ActionCommand.PostComments post() {
        return assertInstanceOf(ActionCommand.PostComments.class, fx.emitted.getLast());
    }

    @Test
    void aHeldBackFindingPostsACommentAndMarksBeforeThePost() {
        atTheLimit();

        fx.saga().on(generated(1));

        assertEquals(ReviewVerdict.COMMENT, post().verdict());
        assertEquals(ReviewVerdict.APPROVE, post().assessment());
        assertTrue(fx.timelineLines.stream().anyMatch(l -> l.startsWith("ReviewVerdictDecided")
                && l.contains("round_limit")), fx.timelineLines.toString());
        assertEquals(List.of(REVIEW_ID + ":" + COMMIT + ":false"), fx.roundState.marks);
    }

    @Test
    void nothingHeldBackApproves() {
        atTheLimit();

        fx.saga().on(generated(0));

        assertEquals(ReviewVerdict.APPROVE, post().verdict());
        assertTrue(fx.roundState.marks.isEmpty(), fx.roundState.marks.toString());
    }

    /** Plan review C1: once the limit held the pull request, a later round at the limit holds again until a reset. */
    @Test
    void anEarlierHoldHoldsAgainWithNothingNewHeldBack() {
        atTheLimit();
        fx.roundState.limitRaised = true;

        fx.saga().on(generated(0));

        assertEquals(ReviewVerdict.COMMENT, post().verdict());
        assertEquals(List.of(REVIEW_ID + ":" + COMMIT + ":false"), fx.roundState.marks);
    }

    /** Review Focus 3: an open Blocker still requests changes; the limit does not soften it into a Comment. */
    @Test
    void anOpenBlockerStillRequestsChanges() {
        atTheLimit();
        fx.openBlockers = 1;

        fx.saga().on(generated(1));

        assertEquals(ReviewVerdict.REQUEST_CHANGES, post().verdict());
        assertTrue(fx.roundState.marks.isEmpty(), fx.roundState.marks.toString());
    }

    /** Plan review I4: a held approval gets no "review: approved" label. */
    @Test
    void aRoundLimitCommentGetsNoApprovedLabel() {
        atTheLimit();
        fx.labels = java.util.Optional.of(true);

        fx.saga().on(generated(1));

        assertEquals(Boolean.FALSE, post().verdictLabels());
    }

    /** Review Focus 5: a Blocker-level repository still writes the limit's line, with no delta and no raised level. */
    @Test
    void theLimitLineIsWrittenAtABlockerLevel() {
        atTheLimit();

        fx.saga().on(generated(1));

        assertTrue(post().findings().summary().startsWith("**Round 8, round limit.** Only a new Blocker is opened on "
                + "this pull request from this round"), post().findings().summary());
    }

    /**
     * Final review I1: round N's post arrives after Re-run as full review replaced the run token on the same head. It
     * must not complete the new run, or that run counts as round 2 and reviews in DELTA.
     */
    @Test
    void aPostOfAnEarlierRunCompletesNothing() {
        fx.saga().on(new dev.codespire.contract.event.IntegrationEvent.CommentsPosted(REVIEW_ID, 412L, COMMIT, "sum-6",
                List.of(), List.of()).withRunToken("TEST-run-6"));

        assertTrue(fx.handledCommands.stream()
                .noneMatch(dev.codespire.contract.command.RecordCommand.RecordCommentsPosted.class::isInstance),
                fx.handledCommands.toString());
    }

    /** The control: the current run's post completes it, and a post with no token (an older worker) does too. */
    @Test
    void aPostOfTheCurrentRunCompletesIt() {
        fx.saga().on(new dev.codespire.contract.event.IntegrationEvent.CommentsPosted(REVIEW_ID, 412L, COMMIT, "sum-7",
                List.of(), List.of()).withRunToken("TEST-run-7"));
        fx.saga().on(new dev.codespire.contract.event.IntegrationEvent.CommentsPosted(REVIEW_ID, 412L, COMMIT, "sum-7",
                List.of(), List.of()));

        assertEquals(2, fx.handledCommands.stream()
                .filter(dev.codespire.contract.command.RecordCommand.RecordCommentsPosted.class::isInstance).count());
    }

    /** Review of PR artyomsv/code-spire#539: a round below the limit (the setting turned off) releases an earlier hold. */
    @Test
    void aRoundBelowTheLimitReleasesAnEarlierHold() {
        fx.posted = OptionalInt.of(7);
        fx.roundState.limitRaised = true;

        fx.saga().on(generated(0));

        assertEquals(ReviewVerdict.APPROVE, post().verdict());
        assertEquals(List.of(REVIEW_ID), fx.roundState.clears);
    }

    /**
     * Review of PR artyomsv/code-spire#539: with a limit set, a round that could not be read keeps an earlier hold; a
     * transient fault is not a person's decision.
     */
    @Test
    void anUnreadableRoundKeepsAnEarlierHold() {
        fx.roundLimit.limit = 8;
        fx.roundState.limitRaised = true;

        fx.saga().on(generated(0));

        assertTrue(fx.roundState.clears.isEmpty(), fx.roundState.clears.toString());
    }

    /** The control: at the limit with an open Blocker nothing is held, and the earlier hold stays. */
    @Test
    void anOpenBlockerAtTheLimitKeepsAnEarlierHold() {
        atTheLimit();
        fx.roundState.limitRaised = true;
        fx.openBlockers = 1;

        fx.saga().on(generated(0));

        assertTrue(fx.roundState.clears.isEmpty(), fx.roundState.clears.toString());
        assertTrue(fx.roundState.marks.isEmpty(), fx.roundState.marks.toString());
    }

    /** The control: below the limit an earlier hold is not read, and the review approves. */
    @Test
    void belowTheLimitNoHoldIsRead() {
        fx.roundLimit.limit = 8;
        fx.posted = OptionalInt.of(3);
        fx.roundState.limitRaised = true;

        fx.saga().on(generated(0));

        assertEquals(ReviewVerdict.APPROVE, post().verdict());
    }
}
