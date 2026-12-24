package dev.codespire.worker.pipeline;

import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.scm.PostedReview;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ReviewSubmission;
import dev.codespire.scm.github.GitHubApiException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A review whose post the forge did not confirm (artyomsv/code-spire#727), through the worker's PostComments. */
class ReviewWorkerUncertainPostTest {

    private UncertainPostFixture fx;
    private UncertainForge sink;

    @BeforeEach
    void setUp() {
        fx = new UncertainPostFixture();
        sink = fx.sink;
    }

    private static RuntimeException ioFailure() {
        return new UncheckedIOException("GitHub API POST I/O failure", new IOException("TEST timed out"));
    }

    private static List<String> threadsOf(CommentsPosted posted) {
        return posted.inline().stream().map(CommentsPosted.PostedInline::threadRef).toList();
    }

    /** One command is one try, so this holds for the last one too: no failure is reported, so no try is needed. */
    @Test
    void anUnconfirmedPostThatTheForgeSavedCompletesTheRound() {
        sink.reviewFailures.add(ioFailure());
        fx.postOneFinding(sink);

        assertEquals(1, fx.emitted.size(), "the round completes once and never fails: " + fx.emitted);
        CommentsPosted posted = fx.lastCommentsPosted();
        assertEquals("rv-saved", posted.reviewRef());
        assertEquals(ReviewVerdict.REQUEST_CHANGES, posted.postedVerdict());
        assertEquals(List.of("saved-" + UncertainPostFixture.KEY_A2), threadsOf(posted));
        assertEquals("run-2", posted.runToken());
        assertTrue(sink.calls.isEmpty(), "no second review, inline post or body update: " + sink.calls);
        assertEquals("review:rv-saved:REQUEST_CHANGES", fx.marks().get("REVIEW"));
    }

    /** A gateway error, a request timeout and an accepted post without an id leave the same doubt as a lost answer. */
    @Test
    void aServerErrorATimeoutAndAnAnswerWithoutAnIdAreLookedForToo() {
        for (int status : List.of(502, 408, 200)) {
            setUp();
            sink.reviewFailures.add(new GitHubApiException(status, "POST", "/reviews"));
            fx.postOneFinding(sink);
            assertEquals("rv-saved", fx.lastCommentsPosted().reviewRef(), "HTTP " + status);
        }
    }

    /** These statuses are not retried by themselves, but the review may appear later: a next try must look again. */
    @Test
    void aTimeoutAndAnAnswerWithoutAnIdStayRetryableWhenNoLookFindsTheReview() {
        for (int status : List.of(408, 200)) {
            setUp();
            sink.savesOnFailure = false;
            sink.reviewFailures.add(new GitHubApiException(status, "POST", "/reviews"));
            fx.postOneFinding(sink);
            ReviewFailed failed = assertInstanceOf(ReviewFailed.class, fx.emitted.getLast());
            assertTrue(failed.retryable(), "HTTP " + status);
            assertTrue(failed.error().contains("HTTP " + status), failed.error());
        }
    }

    @Test
    void aClearRefusalIsNotLookedFor() {
        sink.reviewFailures.add(new GitHubApiException(403, "POST", "/reviews"));
        fx.postOneFinding(sink);
        assertInstanceOf(ReviewFailed.class, fx.emitted.getLast());
        assertEquals(0, sink.looks);
    }

    /** The comments can appear after their review: its threads are waited for, not posted again or called failed. */
    @Test
    void aSavedReviewWhoseCommentsAreNotThereYetIsLookedAtAgain() {
        sink.looksWithoutComments = 1;
        sink.reviewFailures.add(ioFailure());
        fx.postOneFinding(sink);
        assertEquals(2, sink.looks);
        assertEquals(1, fx.lastCommentsPosted().inline().size());
        assertTrue(sink.calls.isEmpty(), sink.calls.toString());
    }

    /**
     * After the last look the review is taken as it is. Neither then nor on a redelivery are its findings posted one by
     * one: that would double comments the forge does not show yet. A redelivery that sees them learns their threads.
     */
    @Test
    void aSavedReviewStillWithoutItsCommentsIsNeverGivenThemTwice() {
        sink.looksWithoutComments = 2 * UncertainPost.LOOKS + 1; // the first delivery's looks, then the second's find and looks
        sink.reviewFailures.add(ioFailure());
        fx.postOneFinding(sink);
        assertEquals(UncertainPost.LOOKS, sink.looks);
        assertEquals(1, fx.emitted.size(), fx.emitted.toString());
        assertEquals("rv-saved", fx.lastCommentsPosted().reviewRef());
        assertTrue(fx.lastCommentsPosted().inline().isEmpty(), "no thread is known");
        assertEquals(List.of("body"), sink.calls, "no second review and no separate inline post");
        assertTrue(sink.updatedReviewBodies.getFirst().contains("Could not be posted inline"));

        fx.postOneFinding(sink); // delivered again, the comments still not visible
        assertFalse(sink.calls.contains("inline"), sink.calls.toString());
        assertTrue(fx.lastCommentsPosted().inline().isEmpty(), "the form of the review is not a thread");

        fx.postOneFinding(sink); // and again, now visible
        assertEquals(List.of("saved-" + UncertainPostFixture.KEY_A2), threadsOf(fx.lastCommentsPosted()));
        assertFalse(sink.calls.contains("inline"), sink.calls.toString());
    }

    @Test
    void aFailedLookIsNotReadAsNoReview() {
        sink.reviewFailures.add(ioFailure());
        sink.lookFailures.add(new GitHubApiException(503, "GET", "/reviews"));
        fx.postOneFinding(sink);
        assertEquals("rv-saved", fx.lastCommentsPosted().reviewRef(), "the next look finds it");
    }

    /** Nothing could be read: the failure says that the review may be there, and the next try looks before it posts. */
    @Test
    void whenNoLookSucceedsTheFailureSaysTheReviewMayBeThere() {
        sink.reviewFailures.add(ioFailure());
        for (int i = 0; i < UncertainPost.LOOKS; i++) {
            sink.lookFailures.add(new GitHubApiException(403, "GET", "/reviews"));
        }
        sink.looksWithoutComments = UncertainPost.LOOKS + 1; // the next try sees the review before its comments
        fx.postOneFinding(sink);
        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, fx.emitted.getLast());
        assertTrue(failed.retryable());
        assertTrue(failed.error().contains("may already be on the pull request"), failed.error());

        fx.postOneFinding(sink);
        assertEquals("rv-saved", fx.lastCommentsPosted().reviewRef());
        assertTrue(sink.reviewPosts.isEmpty(), "never posted a second time");
        assertFalse(sink.calls.contains("inline"), "nor its comments: " + sink.calls);
    }

    @Test
    void anUnconfirmedPostThatTheForgeDoesNotHoldFailsAndIsPostedByTheNextTry() {
        sink.savesOnFailure = false;
        sink.reviewFailures.add(ioFailure());
        fx.postOneFinding(sink);
        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, fx.emitted.getLast());
        assertTrue(failed.retryable());
        assertTrue(failed.error().contains("no look found it"), failed.error());
        assertEquals(UncertainPost.LOOKS, sink.looks);

        fx.postOneFinding(sink);
        assertEquals(1, sink.reviewPosts.size());
        assertEquals("rv-100", fx.lastCommentsPosted().reviewRef());
    }

    /**
     * The body-only step (D7) that was saved but not confirmed still owes its findings one by one. It is looked for as it
     * was sent, without comments, so a comment list that cannot be read does not matter.
     */
    @Test
    void anUnconfirmedBodyOnlyPostStillPostsItsFindingsOneByOne() {
        sink.commentsUnreadable = true;
        sink.reviewFailures.add(new CommentSink.ReviewAnchorRejected("TEST line must be part of the diff", null));
        sink.reviewFailures.add(ioFailure());
        fx.postOneFinding(sink);
        assertEquals(1, sink.looks, "a review without comments is whole at once");
        assertEquals(List.of("inline", "body"), sink.calls);
        assertEquals("rv-saved", fx.lastCommentsPosted().reviewRef());
    }

    /** The forge confirmed the review and then could not list its comments: no failed look takes the review back. */
    @Test
    void aConfirmedReviewWhoseThreadsCannotBeReadCompletesTheRound() {
        sink.commentsUnreadable = true;
        sink.lookFailures.add(new GitHubApiException(502, "GET", "/reviews"));
        sink.reviewFailures.add(UncertainForge.threadsUnread(new ReviewSubmission(ReviewVerdict.REQUEST_CHANGES, "TEST", List.of())));
        fx.postOneFinding(sink);
        assertEquals(UncertainPost.LOOKS, sink.looks);
        assertEquals(1, fx.emitted.size(), fx.emitted.toString());
        assertEquals("rv-saved", fx.lastCommentsPosted().reviewRef());
        assertEquals(ReviewVerdict.REQUEST_CHANGES, fx.lastCommentsPosted().postedVerdict());
        assertEquals(List.of("body"), sink.calls);
    }

    /** A failure can quote a part of the forge's answer, so neither its message nor its stack trace is logged. */
    @Test
    void aForgeAnswerIsNeverLogged() {
        sink.reviewFailures.add(new GitHubApiException(502, "POST", "/reviews", "TEST-private answer"));
        sink.lookFailures.add(new GitHubApiException(502, "GET", "/reviews", "TEST-private answer"));
        try (LogCapture log = LogCapture.of(UncertainPost.class)) {
            fx.postOneFinding(sink);
            assertTrue(log.lines().stream().anyMatch(line -> line.contains("HTTP 502")), log.lines().toString());
            assertTrue(log.lines().stream().noneMatch(line -> line.contains("TEST-private")), log.lines().toString());
        }
        assertEquals("rv-saved", fx.lastCommentsPosted().reviewRef());
    }

    /** Nor is it in the failure that is reported when no look finds the review. */
    @Test
    void aForgeAnswerIsNotInTheReportedFailure() {
        sink.savesOnFailure = false;
        sink.reviewFailures.add(new GitHubApiException(502, "POST", "/reviews", "TEST-private answer"));
        fx.postOneFinding(sink);
        ReviewFailed failed = assertInstanceOf(ReviewFailed.class, fx.emitted.getLast());
        assertTrue(failed.retryable());
        assertTrue(failed.error().contains("HTTP 502"), failed.error());
        assertFalse(failed.error().contains("TEST-private"), failed.error());
    }

    /** The forge answered the post and its comment list can be read, but the comments are not in it yet. */
    @Test
    void aConfirmedReviewWhoseCommentsAreNotListedYetIsLookedAtAgain() {
        sink.confirmsWithoutComments = true;
        fx.postOneFinding(sink);
        assertEquals(1, sink.looks);
        assertEquals(List.of("saved-" + UncertainPostFixture.KEY_A2), threadsOf(fx.lastCommentsPosted()));
        assertEquals(List.of("review"), sink.calls, "one review, and nothing to correct in it");
    }

    /** A review that an earlier delivery left is kept too when its comments cannot be read. */
    @Test
    void aRedeliveryThatCannotReadTheThreadsKeepsTheReview() {
        fx.postOneFinding(sink);
        fx.forgetTheThread(); // it died between the two marks
        fx.postOneFinding(new ThreadsNeverReadable());
        CommentsPosted posted = fx.lastCommentsPosted();
        assertEquals("rv-9", posted.reviewRef());
        assertTrue(posted.inline().isEmpty(), "sent with its comments, so none is posted again");
    }

    private static final class ThreadsNeverReadable extends ReviewWorkerTest.RecordingSink {
        @Override
        public Optional<PostedReview> findReview(RepoRef repo, long prId, String headCommit, ReviewSubmission review) {
            throw new CommentSink.ReviewThreadsUnread(new PostedReview("rv-9", review.verdict(), Map.of()),
                    new GitHubApiException(503, "GET", "/comments"));
        }
    }
}
