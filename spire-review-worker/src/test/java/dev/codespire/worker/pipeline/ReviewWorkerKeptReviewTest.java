package dev.codespire.worker.pipeline;

import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ReviewSubmission;
import dev.codespire.scm.github.GitHubApiException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A review known to be on the forge is not lost by a later call that fails (artyomsv/code-spire#727). */
class ReviewWorkerKeptReviewTest {

    private final UncertainPostFixture fx = new UncertainPostFixture();
    private final UncertainForge sink = fx.sink;

    /** The worker died between its marks and its answer, and the forge cannot be read: the marks hold every reference. */
    @Test
    void aMarkedReviewCompletesWhenTheForgeCannotBeRead() {
        fx.postOneFinding(sink);
        CommentsPosted first = fx.lastCommentsPosted();
        Unreadable forge = new Unreadable(503);
        fx.postOneFinding(forge);
        assertEquals(2, fx.emitted.size(), fx.emitted.toString());
        assertEquals(first.reviewRef(), fx.lastCommentsPosted().reviewRef());
        assertEquals(ReviewVerdict.REQUEST_CHANGES, fx.lastCommentsPosted().postedVerdict());
        assertEquals(first.inline(), fx.lastCommentsPosted().inline());
        assertEquals(0, forge.finds, "nothing is missing, so it is not looked for again");
    }

    /** The older round posted after the newer one was admitted: its marks are not the newer round's (artyomsv/code-spire#783). */
    @Test
    void aRoundThatStartsAfreshPostsItsOwnReviewBesideALateOneOfAnOlderRound() {
        fx.postOneFinding(sink);
        List<CommentsPosted.PostedInline> older = fx.lastCommentsPosted().inline();
        fx.claimRound = 2;
        fx.runToken = "run-3";

        fx.postOneFinding(sink);
        assertEquals(2, sink.reviewPosts.size(), "the newer round posts its own review");
        assertEquals(1, sink.reviewPosts.getLast().comments().size(), "with its own comment");
        List<CommentsPosted.PostedInline> own = fx.lastCommentsPosted().inline();
        assertEquals(1, own.size());
        assertNotEquals(older, own, "on a thread of its own");

        fx.postOneFinding(sink);
        assertEquals(2, sink.reviewPosts.size(), "sent again, it finds its own mark");
        assertEquals(own, fx.lastCommentsPosted().inline());
    }

    /** An older round's post sent again after a newer one posted must not change the review back (artyomsv/code-spire#783). */
    @Test
    void anOlderRoundWritesNothingAfterANewerOnePosted() {
        fx.claimRound = 2;
        fx.postOneFinding(sink);
        List<String> calls = List.copyOf(sink.calls);
        fx.claimRound = 0;
        fx.runToken = "run-1";

        fx.postOneFinding(sink);

        assertEquals(calls, sink.calls, "nothing was written on the forge");
        assertEquals(1, fx.emitted.size(), "and nothing is reported");
    }

    /** Its thread is not known: it is looked for again, and the finding is not posted a second time. */
    @Test
    void aMarkedReviewWithAnUnknownThreadIsLookedForAndKept() {
        fx.postOneFinding(sink);
        String posted = fx.lastCommentsPosted().reviewRef();
        fx.forgetTheThread();
        Unreadable forge = new Unreadable(503);
        fx.postOneFinding(forge);
        assertTrue(assertInstanceOf(ReviewFailed.class, fx.emitted.getLast()).retryable());
        assertEquals(posted, fx.part().receipt.accepted.reviewRef());
        assertEquals(1 + UncertainPost.LOOKS, forge.finds);
        assertTrue(forge.calls.isEmpty());
    }

    /** The mark proves the review, so a list that does not show it yet is looked at again: here the threads come late. */
    @Test
    void aMarkedReviewThatTheForgeListsLateKeepsItsThreads() {
        fx.postOneFinding(sink);
        CommentsPosted first = fx.lastCommentsPosted();
        fx.forgetTheThread();
        ListedLate forge = new ListedLate(first, 1);
        fx.postOneFinding(forge);
        assertEquals(first.reviewRef(), fx.lastCommentsPosted().reviewRef());
        assertEquals(first.inline(), fx.lastCommentsPosted().inline());
        assertEquals(2, forge.finds);
        assertTrue(forge.calls.isEmpty(), forge.calls.toString());
    }

    @Test
    void aMarkedReviewThatTheForgeNeverListsIsKept() {
        fx.postOneFinding(sink);
        CommentsPosted first = fx.lastCommentsPosted();
        fx.forgetTheThread();
        ListedLate forge = new ListedLate(first, Integer.MAX_VALUE);
        fx.postOneFinding(forge);
        assertTrue(assertInstanceOf(ReviewFailed.class, fx.emitted.getLast()).retryable());
        assertEquals(first.reviewRef(), fx.part().receipt.accepted.reviewRef());
        assertEquals(1 + UncertainPost.LOOKS, forge.finds);
        assertTrue(forge.calls.isEmpty());
    }

    /** An older worker's mark does not say how the review was sent, so its finding may be nowhere on the forge. */
    @Test
    void aMarkedReviewOfUnknownFormFailsTheTryWhenItsFindingCannotBeShown() {
        fx.postOneFinding(sink);
        String posted = fx.lastCommentsPosted().reviewRef();
        fx.forgetTheThread();
        Unreadable forge = new Unreadable(503);
        forge.bodyFailure = new GitHubApiException(502, "PUT", "/reviews", "TEST-private answer");
        fx.postOneFinding(forge);
        assertTrue(assertInstanceOf(ReviewFailed.class, fx.emitted.getLast()).retryable());

        sink.foundReview = Optional.of(new PostedReview(posted, ReviewVerdict.REQUEST_CHANGES, Map.of(UncertainPostFixture.KEY_A2, "saved")));
        fx.postOneFinding(sink);
        assertEquals(posted, fx.lastCommentsPosted().reviewRef());
        assertEquals(1, fx.lastCommentsPosted().inline().size(), "the next try finds it");
        assertEquals(1, sink.reviewPosts.size(), "the review is not posted again");
    }

    /** Before a post, a forge that cannot be read fails the try, retryable, and without the forge's words. */
    @Test
    void aFailedLookBeforeThePostIsRetryableAndQuotesNothing() {
        for (int status : List.of(408, 502)) {
            Unreadable forge = new Unreadable(status);
            fx.postOneFinding(forge);
            ReviewFailed failed = assertInstanceOf(ReviewFailed.class, fx.emitted.getLast());
            assertTrue(failed.retryable(), "HTTP " + status);
            assertTrue(failed.error().contains("HTTP " + status), failed.error());
            assertFalse(failed.error().contains("TEST-private"), failed.error());
            assertTrue(forge.reviewPosts.isEmpty(), "not known to be absent, so not posted");
        }
    }

    @Test
    void aRefusedCredentialInTheLookBeforeThePostStaysTerminalAndQuotesNothing() {
        fx.postOneFinding(new Unreadable(401));
        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, fx.emitted.getLast());
        assertFalse(failed.retryable());
        assertTrue(failed.credentialRejected());
        assertTrue(failed.error().contains("HTTP 401"), failed.error());
        assertFalse(failed.error().contains("TEST-private"), failed.error());
    }

    @Test
    void aLimitedLookupKeepsItsDeadlineWithoutResizingThePost() {
        ReviewWorkerTest.RecordingSink forge = new ReviewWorkerTest.RecordingSink() {
            @Override
            public Optional<PostedReview> findReview(RepoRef repo, long prId, String head, ReviewSubmission review) {
                throw new GitHubApiException(403, "GET", "/reviews", "TEST-private", true, 7200);
            }
        };
        forge.bounded = forge.nativeReviews = true;
        fx.postOneFinding(forge);
        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, fx.emitted.getLast());
        assertTrue(failed.retryable());
        assertEquals(7200, failed.retryAfterSeconds());
        assertFalse(failed.contentCreationLimited());
        assertFalse(failed.error().contains("TEST-private"));
        assertTrue(forge.attempts.isEmpty());
    }

    @Test
    void aFoundReviewWaitsForThreadsWithoutUpdatingItsBody() {
        sink.looksWithoutComments = UncertainPost.LOOKS;
        sink.reviewFailures.add(new UncheckedIOException("TEST post", new IOException("TEST timed out")));
        sink.bodyFailure = new GitHubApiException(502, "PUT", "/reviews");
        fx.postOneFinding(sink);
        assertEquals(1, fx.emitted.size(), fx.emitted.toString());
        assertTrue(assertInstanceOf(ReviewFailed.class, fx.emitted.getLast()).retryable());
        assertTrue(sink.calls.isEmpty());
        fx.postOneFinding(sink);
        assertEquals("rv-saved", fx.lastCommentsPosted().reviewRef());
        assertEquals(ReviewVerdict.REQUEST_CHANGES, fx.lastCommentsPosted().postedVerdict());
    }

    /** The one update that must succeed: the finding was posted nowhere, and a next try posts it. */
    @Test
    void aFindingThatIsNowhereOnTheForgeStillFailsTheTry() {
        sink.reviewFailures.add(new CommentSink.ReviewAnchorRejected("TEST line must be part of the diff", null));
        sink.failInlineTimes = 1;
        sink.inlineFailure = new GitHubApiException(502, "POST", "/comments", "TEST-private answer");
        sink.bodyFailure = new GitHubApiException(502, "PUT", "/reviews", "TEST-private answer");
        try (LogCapture log = LogCapture.of(NativeReviewPost.class)) {
            fx.postOneFinding(sink);
            assertTrue(log.lines().stream().anyMatch(line -> line.contains("Inline post failed")), log.lines().toString());
            assertTrue(log.lines().stream().noneMatch(line -> line.contains("TEST-private")), log.lines().toString());
        }
        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, fx.emitted.getLast());
        assertTrue(failed.retryable());
        assertTrue(failed.error().contains("HTTP 502"), failed.error());
        assertFalse(failed.error().contains("TEST-private"), failed.error());

        sink.bodyFailure = null;
        fx.postOneFinding(sink);
        assertEquals(1, fx.lastCommentsPosted().inline().size());
        assertEquals(2, sink.inlineAttempts);
        assertEquals(1, sink.reviewPosts.size(), "the review is not posted again");
    }

    /** A forge whose reviews, or whose login of the bot, cannot be read. */
    private static final class Unreadable extends ReviewWorkerTest.RecordingSink {

        private final int status;
        private int finds;
        /** Thrown by every update of a review's body; null = never. */
        private RuntimeException bodyFailure;

        Unreadable(int status) {
            this.status = status;
            nativeReviews = true;
        }

        @Override
        public Optional<PostedReview> findReview(RepoRef repo, long prId, String headCommit, ReviewSubmission review) {
            finds++;
            throw new GitHubApiException(status, "GET", "/user", "TEST-private answer");
        }

        @Override
        public void updateReviewBody(RepoRef repo, long prId, String reviewRef, String bodyMd) {
            if (bodyFailure != null) {
                throw bodyFailure;
            }
            super.updateReviewBody(repo, prId, reviewRef, bodyMd);
        }
    }

    /** A forge whose list of reviews can be read, but shows the posted review only after some empty looks. */
    private static final class ListedLate extends ReviewWorkerTest.RecordingSink {

        private final CommentsPosted posted;
        private final int emptyLooks;
        private int finds;

        ListedLate(CommentsPosted posted, int emptyLooks) {
            this.posted = posted;
            this.emptyLooks = emptyLooks;
            nativeReviews = true;
        }

        @Override
        public Optional<PostedReview> findReview(RepoRef repo, long prId, String headCommit, ReviewSubmission review) {
            finds++;
            return finds <= emptyLooks ? Optional.empty() : Optional.of(new PostedReview(posted.reviewRef(),
                    posted.postedVerdict(), Map.of(UncertainPostFixture.KEY_A2, posted.inline().getFirst().threadRef())));
        }
    }
}
