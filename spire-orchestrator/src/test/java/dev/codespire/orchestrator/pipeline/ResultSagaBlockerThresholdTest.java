package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import dev.codespire.orchestrator.repository.SeverityLadder;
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
 * The verdict from the Blocker threshold (severity ladder): no new Major is posted, but one that is open from an earlier
 * round still blocks, and a finding in a document never does.
 */
class ResultSagaBlockerThresholdTest {

    private final ResultSagaVerdictFixture fx = new ResultSagaVerdictFixture();

    /** Round 4 with a Blocker threshold of 4: three reviews were posted before it. */
    private void atTheThreshold() {
        fx.ladder = Optional.of(new SeverityLadder(2, 4, false));
        fx.posted = OptionalInt.of(3);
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

    /** Review Focus 1: a Major open from an earlier round holds the pull request, though no new one is posted. */
    @Test
    void anOldMajorStillRequestsChanges() {
        atTheThreshold();
        fx.level = Optional.of(BlockApprovalAt.MINOR);
        fx.majorOnly = true;

        fx.saga().on(generated(0));

        assertEquals(ReviewVerdict.REQUEST_CHANGES, post().verdict());
        assertFalse(decidedForTheLimit(), fx.timelineLines.toString());
    }

    /** A repository at Blocker (the default) approves with a posted Major open, as in any earlier round. */
    @Test
    void anOpenMajorApprovesAtBlockerLevel() {
        atTheThreshold();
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
        atTheThreshold();
        fx.openBlockers = 1;

        fx.saga().on(generated(0));

        assertEquals(ReviewVerdict.REQUEST_CHANGES, post().verdict());
    }

    /** The one-release guard is gone: a result that still counts {@code limitHeld} is decided like any other. */
    @Test
    void aResultThatCountsLimitHeldIsNoLongerHeld() {
        atTheThreshold();
        fx.labels = Optional.of(true);

        fx.saga().on(generated(1));

        assertEquals(ReviewVerdict.APPROVE, post().verdict());
        assertEquals(Boolean.TRUE, post().verdictLabels());
        assertFalse(decidedForTheLimit(), fx.timelineLines.toString());
    }

    private ResultSaga postSaga() {
        ResultSaga saga = fx.saga();
        saga.postPending = new PostPendingStore() {
            @Override void underLock(String id, Runnable work) { work.run(); }
            @Override void done(PostRun run) { }
            @Override boolean revision(PostRun run, int revision) { return revision == 0 && pending(run); }

            @Override
            boolean pending(PostRun run) {
                return run.equals(new PostRun(REVIEW_ID, COMMIT, "TEST-run-7"));
            }
        };
        return saga;
    }

    /**
     * Final review I1: round N's post arrives after Re-run as full review replaced the run token on the same head. It
     * must not complete the new run, or that run counts as round 2 and reviews in DELTA.
     */
    @Test
    void aPostOfAnEarlierRunCompletesNothing() {
        postSaga().on(new dev.codespire.contract.event.IntegrationEvent.CommentsPosted(REVIEW_ID, 412L, COMMIT, "sum-6",
                List.of(), List.of()).withRunToken("TEST-run-6"));

        assertTrue(fx.handledCommands.stream()
                .noneMatch(dev.codespire.contract.command.RecordCommand.RecordCommentsPosted.class::isInstance),
                fx.handledCommands.toString());
    }

    /** A tokenless completion cannot be assigned to a run on a shared head. */
    @Test
    void aPostOfTheCurrentRunCompletesIt() {
        postSaga().on(new dev.codespire.contract.event.IntegrationEvent.CommentsPosted(REVIEW_ID, 412L, COMMIT, "sum-7",
                List.of(), List.of()).withRunToken("TEST-run-7"));
        postSaga().on(new dev.codespire.contract.event.IntegrationEvent.CommentsPosted(REVIEW_ID, 412L, COMMIT, "sum-7",
                List.of(), List.of()));

        assertEquals(1, fx.handledCommands.stream()
                .filter(dev.codespire.contract.command.RecordCommand.RecordCommentsPosted.class::isInstance).count());
    }

    @Test
    void anOpenMinorNoLongerBlocks() {
        atTheThreshold();
        fx.level = Optional.of(BlockApprovalAt.MINOR);
        fx.minorOnly = true;

        fx.saga().on(generated(0));

        assertEquals(ReviewVerdict.APPROVE, post().verdict());
    }

    /** At every level, not only Minor: the round is read for a repository at Major too. */
    @Test
    void aDocumentMajorDoesNotBlockARepositoryAtMajor() {
        documentMajorInRoundOne(false);

        assertEquals(ReviewVerdict.APPROVE, post().verdict());
        assertTrue(post().findings().summary().startsWith("**Round 1.** 1 open finding in a document does not block.\n\n"),
                post().findings().summary());
    }

    @Test
    void aDocumentMajorBlocksWhereDocumentsMay() {
        documentMajorInRoundOne(true);

        assertEquals(ReviewVerdict.REQUEST_CHANGES, post().verdict());
    }

    private void documentMajorInRoundOne(boolean documentsBlock) {
        fx.ladder = Optional.of(new SeverityLadder(2, 4, documentsBlock));
        fx.posted = OptionalInt.of(0);
        fx.level = Optional.of(BlockApprovalAt.MAJOR);
        fx.documentMajorOnly = true;
        fx.saga().on(generated(0));
    }
}
