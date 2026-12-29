package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.event.IntegrationEvent.PostProgress;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.scm.github.GitHubApiException;
import org.junit.jupiter.api.Test;

import java.io.UncheckedIOException;
import java.net.ConnectException;
import java.net.http.HttpConnectTimeoutException;

import static org.junit.jupiter.api.Assertions.*;

class PostingRecoveryTest extends ReviewWorkerFixture {
    private PostComments bounded() {
        sink.nativeReviews = sink.bounded = true;
        diffText = NEW_FILE_DIFF;
        return nativeCommand(oneNewFinding(), ReviewVerdict.APPROVE, true).withRunToken("recovery");
    }

    @Test
    void emptyLookupOnScheduledRevisionCannotRepeatAnUnconfirmedWrite() {
        PostComments command = bounded();
        sink.loseResponse = true;
        worker.postComments(command);
        assertInstanceOf(ReviewFailed.class, emitted.getLast());
        restartPoster();
        sink.hiddenLooks = 1;
        worker.postComments(command.withDispatchRevision(1));
        assertInstanceOf(ReviewFailed.class, emitted.getLast());
        worker.postComments(command.withDispatchRevision(2));
        assertEquals("rv-100", lastCommentsPosted().reviewRef());
        assertEquals(1, sink.attempts.size());
    }

    @Test
    void failedConnectionAllowsTheReviewToBeSentOnRetry() {
        PostComments command = bounded();
        sink.reviewFailures.add(new UncheckedIOException(new ConnectException("TEST refused")));
        worker.postComments(command);
        assertTrue(assertInstanceOf(ReviewFailed.class, emitted.getLast()).retryable());
        restartPoster();
        worker.postComments(command.withDispatchRevision(1));
        assertEquals(1, lastCommentsPosted().inline().size());
        assertEquals(2, sink.attempts.size());
        assertEquals(1, sink.reviewPosts.size());
    }

    @Test
    void connectTimeoutAllowsOnlyTheStandaloneCommentToBeRetried() {
        PostComments command = bounded();
        sink.reviewFailures.add(new CommentSink.ReviewAnchorRejected("TEST", null));
        sink.failInlineTimes = 1;
        sink.inlineFailure = new UncheckedIOException(new HttpConnectTimeoutException("TEST timeout"));
        worker.postComments(command);
        assertTrue(assertInstanceOf(ReviewFailed.class, emitted.getLast()).retryable());
        restartPoster();
        worker.postComments(command.withDispatchRevision(1));
        assertEquals(1, lastCommentsPosted().inline().size());
        assertEquals(2, sink.inlineAttempts);
        assertEquals(1, sink.reviewPosts.size());
    }

    @Test
    void definiteStandaloneRefusalPermitsRetry() {
        PostComments command = bounded();
        sink.reviewFailures.add(new CommentSink.ReviewAnchorRejected("TEST", null));
        sink.failInlineTimes = 1;
        sink.inlineFailure = new GitHubApiException(403, "POST", "/comments");
        worker.postComments(command);
        assertInstanceOf(ReviewFailed.class, emitted.getLast());
        restartPoster();
        worker.postComments(command.withDispatchRevision(1));
        assertEquals(1, lastCommentsPosted().inline().size());
        assertEquals(2, sink.inlineAttempts);
        assertEquals(1, sink.reviewPosts.size());
    }

    @Test
    void throttleBeforePlanningSurvivesLostResult() {
        PostComments command = bounded();
        diffFailure = new GitHubApiException(429, "GET", "/diff", null, true, 7200);
        at(START);
        worker.postComments(command);
        ReviewFailed failure = assertInstanceOf(ReviewFailed.class, emitted.getLast());
        restartPoster();
        diffFailure = null;
        at(START.plusSeconds(1));
        worker.postComments(command);
        assertEquals(failure, emitted.getLast());
        worker.postComments(command.withDispatchRevision(1));
        assertEquals(START.plusSeconds(7200), assertInstanceOf(PostProgress.class, emitted.getLast()).resumeAt());
        assertTrue(sink.attempts.isEmpty());
        at(START.plusSeconds(7200));
        worker.postComments(command.withDispatchRevision(2));
        assertEquals(1, lastCommentsPosted().inline().size());
    }
}
