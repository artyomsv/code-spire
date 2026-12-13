package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand.MergeFindings;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.FindingsMerged;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.encryption.EncryptionService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A merge whose lead reconcile cannot be read ends the review as nothing finished, rather than throwing and being sent
 * again after every lease (review of PR artyomsv/code-spire#542).
 */
class MergeWorkerReconcileTest {

    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final String REVIEW_ID = "review::TEST-WS/TEST-REPO#7";
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";

    @Test
    void anUnreadableReconcileReportsNothingFinished() {
        InMemoryIdempotency idempotency = new InMemoryIdempotency() {
            @Override
            public String payload(String reviewId, String commit, String anchorKey) {
                throw new IllegalStateException("TEST the stored payload could not be opened");
            }
        };
        ObjectMapper mapper = new ObjectMapper();
        AgentReviewWorker agentReviews = new AgentReviewWorker();
        agentReviews.encryption = new EncryptionService(EncryptionService.generateKeysetBase64());
        agentReviews.mapper = mapper;
        String key = AgentReviewWorker.keyOf("security", 1);
        idempotency.markPosted(REVIEW_ID, COMMIT, key, agentReviews.write(
                new ReviewResult(List.of(), "TEST clean", ModelUsage.of("m", 1, 1)),
                AgentReviewWorker.aad(REVIEW_ID, COMMIT, key)));
        List<IntegrationEvent> emitted = new ArrayList<>();
        MergeWorker worker = new MergeWorker();
        worker.idempotency = idempotency;
        worker.agentReviews = agentReviews;
        worker.mapper = mapper;
        worker.results = new ResultsEmitter() {
            @Override
            public void emit(IntegrationEvent event) {
                emitted.add(event);
            }
        };

        worker.merge(new MergeFindings(REVIEW_ID, REPO, 7L, COMMIT, 1, List.of("security"), List.of(), null, List.of(),
                "TEST-scm"));

        FindingsMerged merged = assertInstanceOf(FindingsMerged.class, emitted.getLast());
        assertTrue(merged.answered().isEmpty(), "nothing finished: the orchestrator fails the review");
        assertEquals(List.of(new FailedAgent("security", MergeWorker.RECONCILE_UNREADABLE)), merged.result().failedAgents());
    }
}
