package dev.codespire.orchestrator.lifecycle;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.scm.ThreadRef;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A close whose first try stored the cancel and lost its publish (artyomsv/code-spire#777). */
class ReviewLifecyclePublishAgainTest {

    private static final String REVIEW = "TEST-review";

    private final InMemoryReviewLifecycle log = new InMemoryReviewLifecycle(ignored -> { });
    private final ReviewLifecycleService service = log.service();

    private void requested(String head) {
        service.handle(REVIEW, new RecordCommand.RequestReview(head, "TEST-trigger", false));
    }

    @Test
    void theStoredCancelIsPublishedAgain() {
        requested("a".repeat(40));
        service.handle(REVIEW, new RecordCommand.CancelReview("MERGED"));
        List<EventEnvelope> before = log.published();
        service.publishCancelAgain(REVIEW, "MERGED");
        assertEquals(before.size() + 1, log.published().size());
        assertEquals(before.getLast(), log.published().getLast(), "the same envelope, at the same position");
    }

    /** A reply that was recorded after the cancel does not hide it. */
    @Test
    void aCancelBeforeAReplyIsPublishedAgain() {
        requested("a".repeat(40));
        service.handle(REVIEW, new RecordCommand.CancelReview("MERGED"));
        EventEnvelope cancel = log.published().getLast();
        service.handle(REVIEW, new RecordCommand.RecordFollowUp(new ThreadRef("TEST-thread"), "TEST-comment"));
        int before = log.published().size();
        service.publishCancelAgain(REVIEW, "MERGED");
        assertEquals(before + 1, log.published().size());
        assertEquals(cancel, log.published().getLast());
    }

    /** Another close's cancel, a run that goes on, and a review with no history. */
    @Test
    void nothingElseIsPublishedAgain() {
        service.publishCancelAgain(REVIEW, "MERGED");
        requested("a".repeat(40));
        service.publishCancelAgain(REVIEW, "MERGED");
        service.handle(REVIEW, new RecordCommand.CancelReview("DECLINED"));
        int before = log.published().size();
        service.publishCancelAgain(REVIEW, "MERGED");
        assertEquals(before, log.published().size());
        requested("b".repeat(40));
        before = log.published().size();
        service.publishCancelAgain(REVIEW, "DECLINED");
        assertEquals(before, log.published().size());
    }
}
