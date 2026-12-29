package dev.codespire.worker.pipeline;

import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.port.CommentSink;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.ReviewSubmission;
import dev.codespire.diff.UnifiedDiffParser;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReviewOverflowTest extends ReviewWorkerFixture {
    @Test
    void bodyOnlySuggestionKeepsLiteralCodeAndEscapesHtml() {
        sink.nativeReviews = sink.bounded = true;
        worker.postComments(nativeCommand(List.of(new Finding(null, null, Severity.INFO, "<tag>", "List<String>")),
                ReviewVerdict.COMMENT, true).withRunToken("code"));
        String body = sink.reviewPosts.getFirst().bodyMd();
        assertTrue(body.contains("&lt;tag>"));
        assertTrue(body.contains("List<String>"));
    }

    @Test
    void anOversizedSuggestionHasIndependentCodeFences() {
        sink.nativeReviews = sink.bounded = true;
        at(START);
        String suggestion = "List<String>".repeat(6000);
        PostComments command = nativeCommand(List.of(new Finding(null, null, Severity.INFO, "type", suggestion)),
                ReviewVerdict.COMMENT, true).withRunToken("long-code");
        worker.postComments(command);
        while (emitted.getLast() instanceof IntegrationEvent.PostProgress wait) {
            at(wait.resumeAt());
            worker.postComments(command.withDispatchRevision(wait.dispatchRevision() + 1));
        }
        StringBuilder code = new StringBuilder();
        for (ReviewSubmission page : sink.reviewPosts.subList(1, sink.reviewPosts.size())) {
            assertTrue(ReviewPlan.bytes(page.bodyMd()) <= 65_000);
            String block = page.bodyMd().substring(page.firstLine().length()).strip();
            assertTrue(block.startsWith("```") && block.endsWith("```"));
            code.append(block, 4, block.length() - 4);
        }
        assertEquals(suggestion, code.toString());
    }

    @Test
    void refusalKeepsOversizedEntryFragmentsInOrder() {
        sink.nativeReviews = sink.bounded = true;
        sink.reviewFailures.add(limited());
        at(START);
        Finding longEntry = new Finding(null, null, Severity.INFO, "begin" + "a".repeat(70000) + "end!", null);
        PostComments command = nativeCommand(List.of(longEntry), ReviewVerdict.COMMENT, true).withRunToken("order");
        worker.postComments(command);
        worker.postComments(command.withDispatchRevision(1));
        while (emitted.getLast() instanceof IntegrationEvent.PostProgress wait) {
            at(wait.resumeAt());
            worker.postComments(command.withDispatchRevision(wait.dispatchRevision() + 1));
        }
        String joined = sink.reviewPosts.stream().map(ReviewSubmission::bodyMd)
                .collect(java.util.stream.Collectors.joining());
        assertTrue(joined.indexOf("begin") >= 0 && joined.indexOf("end!") > joined.indexOf("begin"));
    }

    // Before either ceiling, the worker froze all anchors in one part. Running today's
    // single-review path here would already send the last anchor separately.
    private ReviewSubmission olderSubmission(PostComments command) {
        ReviewPart part = new ReviewPart(worker.mapper, idempotency.parts(), ReviewPart.primary(command));
        part.receipt.unanchored = new ArrayList<>();
        part.receipt.groups = ReviewPlan.resolve(command,
                new Diff(COMMIT, UnifiedDiffParser.parse(diffText), false), part.receipt.unanchored);
        part.receipt.posting = command.verdict();
        part.save();
        return new ReviewSubmission(command.verdict(), ReviewText.withRunMarker(HEADER, command.runToken()),
                part.receipt.groups.stream().map(group -> new ReviewSubmission.InlineComment(
                        group.anchor(), group.findings().getFirst().message())).toList());
    }

    @Test
    void anOlderUncertainSubmissionIsReconciledBeforeApplyingTheCeiling() {
        sink.nativeReviews = true;
        diffText = NEW_FILE_DIFF.replace("+1,3", "+1,51") + "+added\n".repeat(48);
        List<Finding> findings = java.util.stream.IntStream.rangeClosed(1, 51)
                .mapToObj(i -> finding("src/New.java", i)).toList();
        PostComments command = nativeCommand(findings, ReviewVerdict.APPROVE, true).withRunToken("upgrade");
        ReviewSubmission original = olderSubmission(command);
        assertEquals(51, original.comments().size());
        // The forge accepted the whole submission, but the worker never saved the response.
        sink.foundReview = sink.postReview(REPO, command.prId(), COMMIT, original);
        sink.foundReviewBody = original.bodyMd();
        restartPoster();
        sink.bounded = true;
        worker.postComments(command.withDispatchRevision(1));
        assertEquals(51, lastCommentsPosted().inline().size());
        assertEquals(sink.foundReview.orElseThrow().reviewRef(), lastCommentsPosted().reviewRef());
        assertEquals(0, sink.inlineAttempts);
        assertEquals(1, sink.reviewPosts.size());

        PostComments missed = command.withRunToken("miss");
        olderSubmission(missed);
        restartPoster();
        at(START);
        worker.postComments(missed.withDispatchRevision(1));
        IntegrationEvent.PostProgress wait = assertInstanceOf(IntegrationEvent.PostProgress.class, emitted.getLast());
        assertEquals(50, sink.reviewPosts.getLast().comments().size());
        at(wait.resumeAt());
        worker.postComments(missed.withDispatchRevision(2));
        assertEquals(1, sink.reviewPosts.getLast().comments().size());
        assertEquals(51, lastCommentsPosted().inline().size());
        assertEquals(3, sink.reviewPosts.size());
        assertEquals(0, sink.inlineAttempts);
    }

    @Test
    void boundedReviewKeepsSharedAnchorsAndSettlesOnlyAfterThePacedContinuation() {
        sink.nativeReviews = sink.bounded = true;
        at(START);
        diffText = NEW_FILE_DIFF.replace("+1,3", "+1,51") + "+added\n".repeat(48);
        List<Finding> findings = new ArrayList<Finding>();
        for (int i = 1; i <= 51; i++) findings.add(finding("src/New.java", i));
        findings.add(new Finding("src/New.java", new LineRange(51, 51), Severity.BLOCKER, "urgent", null));
        findings.add(finding("missing", 99));
        findings.add(new Finding(null, null, Severity.INFO, "no location", null));
        PostComments command = postCommand(oneStillOpenVerdict("prior"), findings, null)
                .withVerdict(ReviewVerdict.REQUEST_CHANGES, ReviewVerdict.REQUEST_CHANGES, true)
                .withRunToken("paced");
        worker.postComments(command);
        IntegrationEvent.PostProgress wait = assertInstanceOf(IntegrationEvent.PostProgress.class, emitted.getLast());
        assertEquals(START.plusSeconds(60), wait.resumeAt());
        assertEquals(1, wait.part());
        ReviewSubmission first = sink.reviewPosts.getFirst();
        assertEquals(50, first.comments().size());
        String shared = first.comments().getFirst().bodyMd();
        assertTrue(shared.contains("msg 51") && shared.indexOf("urgent") > shared.indexOf("msg 51"));
        assertEquals(1, first.comments().get(1).anchor().newLine().intValue());
        assertTrue(first.bodyMd().contains("msg 99"));
        assertTrue(first.bodyMd().contains("no location"));
        assertTrue(sink.repliedThreads.isEmpty());
        restartPoster();
        PostComments next = command.withDispatchRevision(1);
        at(wait.resumeAt().minusMillis(1));
        worker.postComments(next);
        at(wait.resumeAt());
        worker.postComments(command);
        assertEquals(wait, emitted.getLast());
        assertEquals(1, sink.reviewPosts.size());
        diffFailure = new IllegalStateException("TEST diff unavailable");
        worker.postComments(next);
        ReviewSubmission last = sink.reviewPosts.getLast();
        assertEquals(ReviewVerdict.COMMENT, last.verdict());
        assertEquals(50, last.comments().getFirst().anchor().newLine().intValue());
        assertTrue(last.firstLine().contains("code-spire-part:2"));
        assertFalse(last.bodyMd().contains("summary"));
        assertFalse(last.bodyMd().contains("Verdict"));
        CommentsPosted result = lastCommentsPosted();
        assertEquals("rv-100", result.reviewRef());
        assertTrue(result.reviewUrl().endsWith("/rv-100"));
        assertEquals(ReviewVerdict.REQUEST_CHANGES, result.postedVerdict());
        assertEquals(51, result.inline().size());
        assertEquals(1, result.threadOutcomes().size());
        worker.postComments(next);
        assertEquals(result, lastCommentsPosted());
        assertEquals(List.of("prior"), sink.repliedThreads);
        assertTrue(sink.dismissals.isEmpty());
        assertEquals(2, sink.reviewPosts.size());
    }

    @Test
    void oversizedSharedAnchorAndUnanchoredTextSurviveUtf8PageBreaksAndOnlyOneDismissal() {
        sink.nativeReviews = sink.bounded = true;
        at(START);
        String text = "🧪".repeat(18_000);
        PostComments command = nativeCommand(List.of(
                new Finding("src/A.java", new LineRange(2, 2), Severity.MAJOR, "begin" + text + "end", null),
                finding("src/A.java", 2),
                new Finding("missing", new LineRange(4, 4), Severity.INFO, "loose" + text + "<tag>", null)),
                ReviewVerdict.APPROVE, false).withRunToken("long");
        worker.postComments(command);
        while (emitted.getLast() instanceof IntegrationEvent.PostProgress wait) {
            assertTrue(wait.part() < 10);
            at(wait.resumeAt());
            worker.postComments(command.withDispatchRevision(wait.dispatchRevision() + 1));
        }
        assertTrue(lastCommentsPosted().inline().isEmpty());
        assertEquals(1, sink.dismissals.size());
        StringBuilder all = new StringBuilder();
        for (ReviewSubmission page : sink.reviewPosts) {
            assertTrue(ReviewPlan.bytes(page.bodyMd()) <= 65_000);
            assertFalse(page.bodyMd().contains("\uFFFD"));
            all.append(page.bodyMd().substring(page.firstLine().length()).stripLeading());
        }
        assertTrue(all.toString().contains("begin" + text + "end"));
        assertTrue(all.toString().contains("loose" + text + "&lt;tag>"));
        assertTrue(all.toString().contains("msg 2"));
        assertEquals(1, sink.reviewPosts.stream().filter(p -> p.bodyMd().contains("**Verdict:** approve")).count());
    }

    @Test
    void rejectedAnchorBodyUpdateCannotClipAFindingAfterVerdictDowngrade() {
        sink.nativeReviews = sink.bounded = true;
        at(START);
        sink.reviewFailures.add(new CommentSink.ReviewVerdictRefused("TEST", null));
        sink.reviewFailures.add(new CommentSink.ReviewAnchorRejected("TEST", null));
        sink.failInlineTimes = 1;
        sink.inlineFailure = new ReviewWorkerTest.TestScmException(422, false, 0);
        PostComments command = nativeCommand(List.of(
                new Finding("missing", new LineRange(5, 5), Severity.INFO, "loose" + "a".repeat(40_000), null),
                new Finding("src/A.java", new LineRange(2, 2), Severity.MAJOR, "b".repeat(30_000) + "tail", null)),
                ReviewVerdict.APPROVE, true).withRunToken("fallback");
        worker.postComments(command);
        IntegrationEvent.PostProgress wait = assertInstanceOf(IntegrationEvent.PostProgress.class, emitted.getLast());
        String updated = sink.updatedReviewBodies.getFirst();
        assertTrue(updated.contains("**Verdict:** approve") && updated.contains("loose"));
        assertTrue(ReviewPlan.bytes(updated) <= 65_000);
        at(wait.resumeAt());
        worker.postComments(command.withDispatchRevision(1));
        assertEquals(ReviewVerdict.COMMENT, lastCommentsPosted().postedVerdict());
        assertTrue(sink.reviewPosts.getLast().bodyMd().contains("tail"));
        assertFalse(sink.reviewPosts.getLast().bodyMd().contains("Verdict"));
    }

}
