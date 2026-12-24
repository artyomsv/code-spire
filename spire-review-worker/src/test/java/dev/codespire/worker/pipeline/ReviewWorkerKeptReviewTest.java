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
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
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
        assertEquals(1, forge.finds, "nothing is missing, so it is not looked for again");
    }

    /** Its thread is not known: it is looked for again, and the finding is not posted a second time. */
    @Test
    void aMarkedReviewWithAnUnknownThreadIsLookedForAndKept() {
        fx.postOneFinding(sink);
        String posted = fx.lastCommentsPosted().reviewRef();
        fx.forgetTheThread();
        Unreadable forge = new Unreadable(503);
        fx.postOneFinding(forge);
        assertEquals(posted, fx.lastCommentsPosted().reviewRef());
        assertTrue(fx.lastCommentsPosted().inline().isEmpty());
        assertEquals(1 + UncertainPost.LOOKS, forge.finds);
        assertEquals(List.of("body"), forge.calls, "no second review and no separate inline post");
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

    /** The note about comments that are not visible is an extra: the review and its verdict stand without it. */
    @Test
    void aFoundReviewCompletesAlthoughItsBodyCannotBeUpdated() {
        sink.looksWithoutComments = UncertainPost.LOOKS;
        sink.reviewFailures.add(new UncheckedIOException("TEST post", new IOException("TEST timed out")));
        sink.bodyFailure = new GitHubApiException(502, "PUT", "/reviews");
        fx.postOneFinding(sink);
        assertEquals(1, fx.emitted.size(), fx.emitted.toString());
        assertEquals("rv-saved", fx.lastCommentsPosted().reviewRef());
        assertEquals(ReviewVerdict.REQUEST_CHANGES, fx.lastCommentsPosted().postedVerdict());
    }

    /** The one update that must succeed: the finding was posted nowhere, and a next try posts it. */
    @Test
    void aFindingThatIsNowhereOnTheForgeStillFailsTheTry() {
        sink.reviewFailures.add(new CommentSink.ReviewAnchorRejected("TEST line must be part of the diff", null));
        sink.failOnInline = 1;
        sink.bodyFailure = new GitHubApiException(502, "PUT", "/reviews");
        fx.postOneFinding(sink);
        assertTrue(assertInstanceOf(ReviewFailed.class, fx.emitted.getLast()).retryable());

        sink.bodyFailure = null;
        fx.postOneFinding(sink);
        assertEquals(1, fx.lastCommentsPosted().inline().size());
        assertEquals(1, sink.reviewPosts.size(), "the review is not posted again");
    }

    /** A forge whose reviews, or whose login of the bot, cannot be read. */
    private static final class Unreadable extends ReviewWorkerTest.RecordingSink {

        private final int status;
        private int finds;

        Unreadable(int status) {
            this.status = status;
            nativeReviews = true;
        }

        @Override
        public Optional<PostedReview> findReview(RepoRef repo, long prId, String headCommit, ReviewSubmission review) {
            finds++;
            throw new GitHubApiException(status, "GET", "/user", "TEST-private answer");
        }
    }
}
