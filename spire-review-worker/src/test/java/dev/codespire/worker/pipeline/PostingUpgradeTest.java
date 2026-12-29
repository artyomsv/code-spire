package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.scm.PostedReview;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PostingUpgradeTest extends ReviewWorkerFixture {
    @Test
    void oldStandaloneAnchorIsPartOfTheRecoveredReview() {
        sink.nativeReviews = sink.bounded = true;
        diffText = NEW_FILE_DIFF.replace("+1,3", "+1,51") + "+added\n".repeat(48);
        List<Finding> findings = IntStream.rangeClosed(1, 51).mapToObj(i -> finding("src/New.java", i)).toList();
        PostComments command = nativeCommand(findings, ReviewVerdict.APPROVE, true).withRunToken("run-2");
        idempotency.markPosted(REVIEW_ID, COMMIT, "REVIEW", "review:old:APPROVE");
        idempotency.markPosted(REVIEW_ID, COMMIT, ReviewForm.KEY, "WITH_FIRST_COMMENTS");
        idempotency.markPosted(REVIEW_ID, COMMIT, "src/New.java:51:NEW", "standalone");
        Map<String, String> threads = new java.util.HashMap<>();
        for (int i = 1; i <= 50; i++) threads.put("src/New.java:" + i + ":NEW", "old-" + i);
        sink.foundReview = Optional.of(new PostedReview("old", ReviewVerdict.APPROVE, threads));
        sink.foundReviewBody = HEADER + RUN_MARKER;
        worker.postComments(command);
        assertEquals(51, lastCommentsPosted().inline().size());
        assertEquals("standalone", lastCommentsPosted().inline().getLast().threadRef());
        assertTrue(sink.calls.isEmpty());
    }

    @Test
    void oldBotResolutionStillOwesOneReplyAndOldRepliesAreFinal() {
        sink.nativeReviews = true;
        idempotency.markPosted(REVIEW_ID, COMMIT, "resolve:t-1", "bot");
        idempotency.markPosted(REVIEW_ID, COMMIT, "reply:t-2", "prior");
        sink.resolveResult = CommentSink.ThreadResolution.ALREADY_RESOLVED;
        PostComments command = postCommand(verdictsRSA(), List.of(), null)
                .withVerdict(ReviewVerdict.APPROVE, ReviewVerdict.APPROVE, true).withRunToken("upgrade");
        worker.postComments(command);
        assertEquals(List.of("t-3"), sink.resolvedThreads);
        assertEquals(List.of("t-1"), sink.repliedThreads);
        assertEquals("prior", lastCommentsPosted().threadOutcomes().get(1).replyCommentId());
    }

    @Test
    void lateStandaloneReceiptWinsOverAnEmptyRead() {
        sink.nativeReviews = sink.bounded = true;
        sink.loseInline = true;
        sink.reviewFailures.add(new CommentSink.ReviewAnchorRejected("TEST", null));
        PostComments command = nativeCommand(List.of(finding("src/A.java", 2)), ReviewVerdict.APPROVE, true)
                .withRunToken("standalone");
        worker.postComments(command);
        String body = sink.inlineBodies.removeFirst();
        worker.postComments(command.withDispatchRevision(1));
        assertTrue(assertInstanceOf(ReviewFailed.class, emitted.getLast()).retryable());
        sink.inlineBodies.add(body);
        worker.postComments(command.withDispatchRevision(2));
        assertEquals(1, lastCommentsPosted().inline().size());
        assertEquals(List.of("review", "inline"), sink.calls);
    }
}
