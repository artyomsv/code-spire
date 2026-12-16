package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;

import static dev.codespire.orchestrator.pipeline.ResultSagaVerdictFixture.COMMIT;
import static dev.codespire.orchestrator.pipeline.ResultSagaVerdictFixture.REVIEW_ID;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The round limit's verdict (docs/superpowers/specs/2026-12-16-round-limit-blockers-and-majors-design.md §3, §4): the
 * worker posts what blocks, so the verdict is the repository's level as in any round from the threshold, and nothing
 * is held for a person. A result from an older worker that counted listed Majors in {@code limitHeld} still does not
 * approve, for one release.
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

    private boolean decidedForTheLimit() {
        return fx.timelineLines.stream().anyMatch(l -> l.startsWith("ReviewVerdictDecided") && l.contains("round_limit"));
    }

    /** A posted Major open at the limit requests changes where the repository blocks at Major. */
    @Test
    void anOpenMajorAtTheLimitRequestsChangesAtMajorLevel() {
        atTheLimit();
        fx.level = Optional.of(BlockApprovalAt.MAJOR);
        fx.majorOnly = true;

        fx.saga().on(generated(0));

        assertEquals(ReviewVerdict.REQUEST_CHANGES, post().verdict());
        assertFalse(decidedForTheLimit(), fx.timelineLines.toString());
        assertTrue(fx.roundState.marks.isEmpty(), fx.roundState.marks.toString());
        assertEquals(List.of(REVIEW_ID), fx.roundState.clears);
    }

    /** A repository at Blocker (the default) approves with a posted Major open, as in any earlier round. */
    @Test
    void anOpenMajorAtTheLimitApprovesAtBlockerLevel() {
        atTheLimit();
        fx.majorOnly = true;
        fx.labels = Optional.of(true);

        fx.saga().on(generated(0));

        assertEquals(ReviewVerdict.APPROVE, post().verdict());
        assertEquals(Boolean.TRUE, post().verdictLabels());
        assertFalse(decidedForTheLimit(), fx.timelineLines.toString());
    }

    /** An open Blocker still requests changes. */
    @Test
    void anOpenBlockerStillRequestsChanges() {
        atTheLimit();
        fx.openBlockers = 1;

        fx.saga().on(generated(0));

        assertEquals(ReviewVerdict.REQUEST_CHANGES, post().verdict());
    }

    /** One release: an older worker's result with listed Majors posts a Comment and gets no approved label. */
    @Test
    void anOlderWorkersHeldResultDoesNotApprove() {
        atTheLimit();
        fx.labels = Optional.of(true);

        fx.saga().on(generated(1));

        assertEquals(ReviewVerdict.COMMENT, post().verdict());
        assertEquals(ReviewVerdict.APPROVE, post().assessment());
        assertEquals(Boolean.FALSE, post().verdictLabels());
        assertTrue(decidedForTheLimit(), fx.timelineLines.toString());
    }

    /** One release: the held head is marked before the post is sent, so a factory land waits for a person. */
    @Test
    void anOlderWorkersHeldResultMarksItsHeadBeforeThePost() {
        atTheLimit();

        fx.saga().on(generated(1));

        assertEquals(List.of(REVIEW_ID + ":" + COMMIT + ":false"), fx.roundState.marks);
        assertTrue(fx.roundState.clears.isEmpty(), fx.roundState.clears.toString());
    }

    /** The limit's line is written at a Blocker level too, and names what the limit posts. */
    @Test
    void theLimitLineIsWrittenAtABlockerLevel() {
        atTheLimit();

        fx.saga().on(generated(0));

        assertTrue(post().findings().summary().startsWith("**Round 8, round limit.** From this round only a new Blocker, "
                + "or a new Major on a changed line, is posted."), post().findings().summary());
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
}
