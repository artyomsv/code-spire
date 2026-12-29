package dev.codespire.worker.pipeline;

import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.review.Severity;
import dev.codespire.scm.bitbucket.BitbucketApiException;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReviewRefusalTest extends ReviewWorkerFixture {
    @Test
    void standaloneRefusalAfterAnchorRejectionUpdatesAcceptedBodyOnce() {
        sink.nativeReviews = sink.bounded = true;
        diffText = NEW_FILE_DIFF;
        sink.reviewFailures.add(new CommentSink.ReviewAnchorRejected("TEST", null));
        sink.failInlineTimes = 1;
        sink.inlineFailure = limited();
        PostComments command = nativeCommand(oneNewFinding(), ReviewVerdict.APPROVE, true).withRunToken("fallback");
        worker.postComments(command);
        assertTrue(assertInstanceOf(ReviewFailed.class, emitted.getLast()).contentCreationLimited());
        restartPoster();
        worker.postComments(command);
        worker.postComments(command.withDispatchRevision(1));
        assertEquals(1, sink.inlineAttempts);
        assertEquals(1, sink.reviewPosts.size());
        assertEquals(1, sink.updatedReviewBodies.size());
        assertTrue(sink.updatedReviewBodies.getFirst().contains("msg 3"));
        assertEquals("rv-100", lastCommentsPosted().reviewRef());
    }

    @Test
    void refusalSplitsBodyAtRealEntriesWithoutRepeatingSummary() {
        sink.nativeReviews = sink.bounded = true;
        sink.reviewFailures.add(limited());
        at(START);
        PostComments command = nativeCommand(List.of(finding("missing", 1),
                new Finding(null, null, Severity.INFO, "entry two\n- still two", null),
                finding("missing", 3), finding("missing", 4)), ReviewVerdict.APPROVE, true).withRunToken("body");
        worker.postComments(command);
        worker.postComments(command.withDispatchRevision(1));
        IntegrationEvent.PostProgress wait = assertInstanceOf(IntegrationEvent.PostProgress.class, emitted.getLast());
        at(wait.resumeAt());
        worker.postComments(command.withDispatchRevision(2));
        assertTrue(lastCommentsPosted().inline().isEmpty());
        assertEquals(2, sink.reviewPosts.size());
        String primary = sink.reviewPosts.getFirst().bodyMd();
        String continued = sink.reviewPosts.getLast().bodyMd();
        assertTrue(primary.contains("msg 1") && primary.contains("still two") && !primary.contains("msg 3"));
        assertTrue(continued.contains("msg 3") && continued.contains("msg 4"));
        assertFalse(continued.contains("summary") || continued.contains("entry two"));
    }

    @Test
    void repeatedRefusalsReachBodyThenStopAtTheSummary() {
        diffText = NEW_FILE_DIFF;
        sink.nativeReviews = sink.bounded = true;
        PostComments command = nativeCommand(List.of(finding("src/New.java", 1), finding("src/New.java", 2)),
                ReviewVerdict.REQUEST_CHANGES, true).withRunToken("minimum");
        for (int i = 0; i < 4; i++) {
            sink.reviewFailures.add(limited());
            PostComments dispatch = command.withDispatchRevision(i);
            worker.postComments(dispatch);
            ReviewFailed failure = assertInstanceOf(ReviewFailed.class, emitted.getLast());
            assertEquals(i < 3, failure.retryable());
            assertTrue(failure.contentCreationLimited());
            restartPoster();
            worker.postComments(dispatch);
            assertEquals(failure, emitted.getLast());
            assertEquals(i + 1, sink.attempts.size());
        }
        assertEquals(List.of(2, 1, 0, 0), sink.attempts.stream().map(r -> r.comments().size()).toList());
        assertTrue(sink.attempts.get(2).bodyMd().contains("msg 1"));
        assertFalse(sink.attempts.get(3).bodyMd().contains("msg 1"));
        assertTrue(((ReviewFailed) emitted.getLast()).error().contains("No smaller"));
        assertTrue(sink.reviewPosts.isEmpty());
    }

    @Test
    void crashBeforeFailureCheckpointReconcilesAndAvoidsAnUnchangedWrite() {
        diffText = NEW_FILE_DIFF;
        sink.nativeReviews = sink.bounded = true;
        PostComments command = nativeCommand(List.of(finding("src/New.java", 1), finding("src/New.java", 2)),
                ReviewVerdict.APPROVE, true).withRunToken("interrupted");
        sink.reviewFailures.add(limited());
        idempotency = new InMemoryIdempotency() {
            boolean interrupt = true;
            @Override ReviewPartStore parts() {
                return new ReviewPartStore(null, null) {
                    @Override <T> T exclusive(Key key, java.util.function.Supplier<T> work) { return work.get(); }
                    @Override String load(Key key) { return parts.get(key); }
                    @Override void save(Key key, String json) {
                        if (interrupt && json.contains("\"contentCreationLimited\":true")) {
                            interrupt = false;
                            throw new IllegalStateException("TEST crash");
                        }
                        parts.put(key, json);
                    }
                };
            }
        };
        worker.idempotency = idempotency;
        org.junit.jupiter.api.Assertions.assertThrows(RuntimeException.class, () -> worker.postComments(command));
        assertTrue(emitted.isEmpty());
        restartPoster();
        worker.postComments(command);
        assertTrue(assertInstanceOf(ReviewFailed.class, emitted.getLast()).retryable());
        assertEquals(1, sink.attempts.size());
        worker.postComments(command.withDispatchRevision(1));
        assertTrue(sink.reviewPosts.isEmpty());
        assertEquals(1, sink.attempts.size());
    }

    @Test
    void lateAcceptanceAfterCrashPreservesOriginalMembership() {
        diffText = NEW_FILE_DIFF;
        sink.nativeReviews = sink.bounded = true;
        PostComments command = nativeCommand(List.of(finding("src/New.java", 1), finding("src/New.java", 2)),
                ReviewVerdict.APPROVE, true).withRunToken("late");
        sink.loseResponse = true;
        worker.postComments(command);
        // Restore the durable checkpoint immediately before the lost response.
        ReviewPart part = new ReviewPart(worker.mapper, idempotency.parts(), ReviewPart.primary(command));
        part.receipt.failure = null;
        part.save();
        restartPoster();
        failFirstLookup(command);
        sink.hiddenLooks = 1;
        worker.postComments(command.withDispatchRevision(1));
        assertTrue(assertInstanceOf(ReviewFailed.class, emitted.getLast()).retryable());
        worker.postComments(command.withDispatchRevision(2));
        assertEquals(2, lastCommentsPosted().inline().size());
        assertEquals(1, sink.attempts.size());
        assertEquals(1, sink.reviewPosts.size());
    }

    private void failFirstLookup(PostComments command) {
        ReviewWorkerTest.RecordingSink remote = sink;
        sink = new ReviewWorkerTest.RecordingSink() {
            @Override public java.util.Optional<dev.codespire.contract.scm.PostedReview> findReview(
                    dev.codespire.contract.scm.RepoRef repo, long pr, String head,
                    dev.codespire.contract.scm.ReviewSubmission review) {
                throw new CommentSink.LookupIncomplete();
            }
        };
        sink.nativeReviews = sink.bounded = true;
        worker.postComments(command);
        sink = remote;
    }

    @Test
    void refusalOfAContinuationKeepsPrimaryAndSplitsOnlyRemainingGroups() {
        sink.nativeReviews = sink.bounded = true;
        diffText = NEW_FILE_DIFF.replace("+1,3", "+1,54") + "+added\n".repeat(51);
        List<Finding> findings = java.util.stream.IntStream.rangeClosed(1, 54)
                .mapToObj(i -> finding("src/New.java", i)).toList();
        PostComments command = nativeCommand(findings, ReviewVerdict.APPROVE, true).withRunToken("later");
        at(START);
        worker.postComments(command);
        at(START.plusSeconds(60));
        sink.reviewFailures.add(limited());
        worker.postComments(command.withDispatchRevision(1));
        ReviewFailed failure = assertInstanceOf(ReviewFailed.class, emitted.getLast());
        assertTrue(failure.contentCreationLimited() && failure.retryable());
        restartPoster();
        at(START.plusSeconds(70));
        worker.postComments(command.withDispatchRevision(1));
        assertEquals(failure, emitted.getLast());
        assertEquals(2, sink.attempts.size());
        worker.postComments(command.withDispatchRevision(2));
        at(START.plusSeconds(130));
        worker.postComments(command.withDispatchRevision(3));
        assertEquals(List.of(50, 4, 2, 2), sink.attempts.stream().map(r -> r.comments().size()).toList());
        assertEquals(54, lastCommentsPosted().inline().size());
        assertEquals("rv-100", lastCommentsPosted().reviewRef());
        assertEquals(ReviewVerdict.COMMENT, sink.reviewPosts.get(1).verdict());
    }

    @Test
    void failedDispatchCannotWriteAgainUntilANewRevisionArrives() {
        sink.nativeReviews = sink.bounded = true;
        sink.reviewFailures.add(new BitbucketApiException(503, "POST", "/reviews"));
        PostComments command = nativeCommand(oneNewFinding(), ReviewVerdict.APPROVE, true).withRunToken("retry");
        worker.postComments(command);
        ReviewFailed failure = assertInstanceOf(ReviewFailed.class, emitted.getLast());
        worker.postComments(command);
        assertEquals(failure, emitted.getLast());
        assertTrue(sink.reviewPosts.isEmpty());
        worker.postComments(command.withDispatchRevision(1));
        assertEquals(1, lastCommentsPosted().dispatchRevision());
        assertEquals(1, sink.reviewPosts.size());
    }

}
