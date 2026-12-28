package dev.codespire.worker.pipeline;

import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.event.ReviewFailurePhase;
import dev.codespire.contract.scm.ReviewSubmission;
import dev.codespire.scm.github.GitHubApiException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.HashSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A review with more comments than one review takes, and a review the forge refuses (artyomsv/code-spire#721). */
class ReviewWorkerLargeReviewTest {

    private static final int FINDINGS = CommentLimit.COMMENTS + 2;

    private final UncertainPostFixture fx = new UncertainPostFixture();

    @Test
    void theCommentsOverTheLimitFollowTheReviewAndEachHasItsThread() {
        fx.postFindings(fx.sink, FINDINGS);

        ReviewSubmission review = fx.sink.reviewPosts.getFirst();
        assertEquals(1, fx.sink.reviewPosts.size());
        assertEquals(CommentLimit.COMMENTS, review.comments().size());
        assertTrue(review.comments().stream().anyMatch(c -> c.bodyMd().contains("TEST finding " + FINDINGS + ".")),
                "the blocker comes last and goes with the review");
        assertEquals(2, fx.sink.inlineAttempts, "the other two follow one by one");
        assertEveryFindingHasAThread(fx.lastCommentsPosted());
        assertEquals(0, fx.sink.updatedReviewBodies.size(), "the body has nothing to add");
    }

    /** The control: nothing follows a review that takes every comment. */
    @Test
    void nothingFollowsAReviewAtTheLimit() {
        fx.postFindings(fx.sink, CommentLimit.COMMENTS);

        assertEquals(CommentLimit.COMMENTS, fx.sink.reviewPosts.getFirst().comments().size());
        assertEquals(0, fx.sink.inlineAttempts);
    }

    /** A comment that could not follow is named in the body, and a next delivery posts only that one. */
    @Test
    void aCommentThatFailsIsNamedAndPostedByTheNextDelivery() {
        fx.sink.failOnInline = 1;
        fx.postFindings(fx.sink, FINDINGS);
        assertEquals(FINDINGS - 1, fx.lastCommentsPosted().inline().size());
        assertTrue(fx.sink.updatedReviewBodies.getLast().contains("TEST finding 50."), fx.sink.updatedReviewBodies.getLast());

        fx.sink.failOnInline = 0;
        fx.postFindings(fx.sink, FINDINGS);
        assertEquals(1, fx.sink.reviewPosts.size(), "the review is not posted again");
        assertEquals(3, fx.sink.inlineAttempts);
        assertEveryFindingHasAThread(fx.lastCommentsPosted());
    }

    /** The finding is nowhere on the forge then, so the round must not complete. */
    @Test
    void aCommentThatIsNeitherPostedNorNamedFailsTheTry() {
        fx.sink.failOnInline = 1;
        fx.sink.bodyFailure = new GitHubApiException(503, "PUT", "/reviews/1");
        fx.postFindings(fx.sink, FINDINGS);

        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, fx.emitted.getLast());
        assertEquals(ReviewFailurePhase.POST_COMMENTS, failed.phase());
        assertTrue(failed.retryable());
    }

    /** The comments without a thread went with the review, so the note about them is an extra, as for a small review. */
    @Test
    void aLargeReviewCompletesWhenOnlyTheNoteAboutSentCommentsFails() {
        fx.sink.confirmsWithoutComments = true;
        fx.sink.looksWithoutComments = UncertainPost.LOOKS;
        fx.sink.bodyFailure = new GitHubApiException(403, "PUT", "/reviews/1");
        fx.postFindings(fx.sink, FINDINGS);

        assertEquals(2, fx.lastCommentsPosted().inline().size(), "the two that followed");
    }

    /** The review was sent with its first comments only, so only those are waited for; the rest still follow. */
    @Test
    void aLargeReviewWithALostAnswerIsFoundAndItsRestFollows() {
        fx.sink.reviewFailures.add(new UncheckedIOException("TEST lost answer", new IOException("TEST")));
        fx.postFindings(fx.sink, FINDINGS);

        assertEquals(1, fx.sink.looks, "the first look is whole");
        assertEquals(0, fx.sink.reviewPosts.size(), "the lost one is on the forge and none is posted after it");
        assertEquals(2, fx.sink.inlineAttempts);
        assertEveryFindingHasAThread(fx.lastCommentsPosted());
    }

    /** The next delivery knows that only the first comments were sent: it does not look again and again for the others. */
    @Test
    void theNextDeliveryFindsALargeReviewAtItsFirstLook() {
        loseTheAnswerAndEveryLook();
        int before = fx.sink.looks;

        fx.postFindings(fx.sink, FINDINGS);
        assertEquals(before + 1, fx.sink.looks);
        assertEquals(2, fx.sink.inlineAttempts);
        assertEveryFindingHasAThread(fx.lastCommentsPosted());
    }

    /** All comments were sent, and the forge does not list two of them: they may be there, so they are only named. */
    @Test
    void aCommentThatWasSentButIsNotListedIsNotPostedAgain() {
        loseTheAnswerAndEveryLook();
        fx.sentWithEveryComment();

        fx.postFindings(fx.sink, FINDINGS);
        assertEquals(0, fx.sink.inlineAttempts);
        assertEquals(CommentLimit.COMMENTS, fx.lastCommentsPosted().inline().size());
    }

    /** A worker from before the limit sent every comment with the review: all their threads are taken over. */
    @Test
    void aLargeReviewOfAnOlderWorkerKeepsAllItsThreads() {
        loseTheAnswerAndEveryLook();
        fx.sentWithEveryComment();
        fx.sink.holdsEveryAskedComment = true;

        fx.postFindings(fx.sink, FINDINGS);
        assertEquals(0, fx.sink.inlineAttempts, "no comment is posted twice");
        assertEveryFindingHasAThread(fx.lastCommentsPosted());
    }

    /** GitHub's secondary limit is a 403 that names a rate limit. */
    @Test
    void aReviewRefusedForALimitIsReportedWithItsRunAndTheWait() {
        fx.sink.reviewFailures.add(new GitHubApiException(403, "POST", "/reviews", "TEST secondary rate limit", true, 3600));
        fx.postOneFinding(fx.sink);

        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, fx.emitted.getLast());
        assertEquals(ReviewFailurePhase.POST_REFUSED, failed.phase());
        assertTrue(failed.retryable());
        assertTrue(failed.error().contains("TEST secondary rate limit"), failed.error());
        assertEquals("run-2", failed.runToken());
        assertEquals(3600, failed.retryAfterSeconds());
    }

    /** A lost answer may have left the review on the forge, and a missing permission is no limit. */
    @Test
    void everyOtherPostingFailureKeepsItsPhase() {
        fx.sink.savesOnFailure = false;
        fx.sink.reviewFailures.add(new UncheckedIOException("TEST lost answer", new IOException("TEST")));
        fx.postOneFinding(fx.sink);
        ReviewFailed lost = assertInstanceOf(ReviewFailed.class, fx.emitted.getLast());
        assertEquals(ReviewFailurePhase.POST_COMMENTS, lost.phase());
        assertEquals("run-2", lost.runToken());
        assertNull(lost.retryAfterSeconds());

        fx.sink.reviewFailures.add(new GitHubApiException(403, "POST", "/reviews"));
        fx.postOneFinding(fx.sink);
        ReviewFailed refused = assertInstanceOf(ReviewFailed.class, fx.emitted.getLast());
        assertEquals(ReviewFailurePhase.POST_COMMENTS, refused.phase());
    }

    /** The review is on the forge, and this delivery ends without knowing it. */
    private void loseTheAnswerAndEveryLook() {
        fx.sink.reviewFailures.add(new UncheckedIOException("TEST lost answer", new IOException("TEST")));
        for (int look = 0; look < UncertainPost.LOOKS; look++) {
            fx.sink.lookFailures.add(new GitHubApiException(503, "GET", "/reviews"));
        }
        fx.postFindings(fx.sink, FINDINGS);
        assertInstanceOf(ReviewFailed.class, fx.emitted.getLast());
    }

    private static void assertEveryFindingHasAThread(CommentsPosted posted) {
        assertEquals(FINDINGS, posted.inline().size());
        HashSet<String> threads = new HashSet<>();
        posted.inline().forEach(inline -> threads.add(inline.threadRef()));
        assertEquals(FINDINGS, threads.size(), "each one its own");
    }
}
