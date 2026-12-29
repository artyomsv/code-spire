package dev.codespire.worker.pipeline;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.ActionCommand.MergeFindings;
import dev.codespire.contract.event.IntegrationEvent;
import dev.codespire.contract.event.IntegrationEvent.FindingsMerged;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.worker.adapters.WorkerScmClients;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A merge whose lead reconcile cannot be opened ends the review as nothing finished; a database fault while reading it
 * is retried instead (review of PR artyomsv/code-spire#542).
 */
class MergeWorkerReconcileTest {

    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final String REVIEW_ID = "review::TEST-WS/TEST-REPO#7";
    private static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";
    private static final MergeFindings MERGE = new MergeFindings(REVIEW_ID, REPO, 7L, COMMIT, 1, List.of("security"),
            List.of(), null, List.of(), "TEST-scm");

    private final List<IntegrationEvent> emitted = new ArrayList<>();

    /** A merge worker whose store holds one agent answer and fails the reconcile read with {@code fault}. */
    private MergeWorker workerFailingWith(IllegalStateException fault) {
        return workerWith(new InMemoryIdempotency() {
            @Override
            public String payload(String reviewId, String commit, String anchorKey) {
                throw fault;
            }
        });
    }

    /** A merge worker on a store that then holds one agent answer. */
    private MergeWorker workerWith(InMemoryIdempotency idempotency) {
        ObjectMapper mapper = new ObjectMapper();
        AgentReviewWorker agentReviews = new AgentReviewWorker();
        agentReviews.encryption = new EncryptionService(EncryptionService.generateKeysetBase64());
        agentReviews.mapper = mapper;
        String key = AgentReviewWorker.keyOf("security", 1);
        idempotency.markPosted(REVIEW_ID, COMMIT, key, agentReviews.write(
                new ReviewResult(List.of(), "TEST clean", ModelUsage.of("m", 1, 1)),
                AgentReviewWorker.aad(REVIEW_ID, COMMIT, key)));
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
        worker.scm = new WorkerScmClients() {
            @Override
            public Clients forCommand(ActionCommand command) {
                return new Clients(null, new ReviewWorkerTest.RecordingSink());
            }
        };
        return worker;
    }

    /** The lead stored its reconcile in the claims of its round, so the merge looks there (artyomsv/code-spire#783). */
    @Test
    void theMergeNamesTheFilesThatItsOwnReconcileCut() throws Exception {
        MergeWorker worker = workerWith(new InMemoryIdempotency());
        storeReconcile(worker, COMMIT, "src/OlderRound.java");
        storeReconcile(worker, COMMIT + "#3", "src/OwnRound.java");

        worker.merge(MERGE.withClaimRound(3));

        assertMergedWithout("src/OwnRound.java");
    }

    /** A worker from before claim rounds made the call: a cut review must not look complete, or it can approve. */
    @Test
    void aReconcileUnderTheSharedClaimsStillMarksTheReviewAsCut() throws Exception {
        MergeWorker worker = workerWith(new InMemoryIdempotency());
        storeReconcile(worker, COMMIT, "src/Cut.java");
        FindingVerdict open = new FindingVerdict("TEST-thread", "src/A.java", 12, FindingVerdict.Status.STILL_OPEN, "TEST");

        worker.merge(new MergeFindings(REVIEW_ID, REPO, 7L, COMMIT, 1, List.of("security"), List.of(), null,
                List.of(open), "TEST-scm").withClaimRound(3));

        assertMergedWithout("src/Cut.java");
    }

    /** The lead had no open finding to judge, so a reconcile under the shared claims is an older round's. */
    @Test
    void aLeadThatMadeNoReconcileTakesNoneOfAnOlderRound() throws Exception {
        MergeWorker worker = workerWith(new InMemoryIdempotency());
        storeReconcile(worker, COMMIT, "src/OlderRound.java");

        worker.merge(MERGE.withClaimRound(3));

        assertFalse(assertInstanceOf(FindingsMerged.class, emitted.getLast()).result().truncated());
    }

    private static void storeReconcile(MergeWorker worker, String space, String omitted) throws Exception {
        worker.idempotency.markPosted(REVIEW_ID, space, ReconcileCall.RECONCILE_KEY, worker.mapper.writeValueAsString(
                new ReconcileCall.ReconcileOutcome(List.of(), null, true, List.of(omitted), List.of())));
    }

    private void assertMergedWithout(String omitted) {
        FindingsMerged merged = assertInstanceOf(FindingsMerged.class, emitted.getLast());
        assertEquals(List.of("security"), merged.answered());
        assertTrue(merged.result().truncated());
        assertEquals(List.of(omitted), merged.result().omittedFiles());
    }

    @Test
    void anUnreadableReconcileReportsNothingFinished() {
        workerFailingWith(new UnreadablePayloadException("TEST could not be opened")).merge(MERGE);

        FindingsMerged merged = assertInstanceOf(FindingsMerged.class, emitted.getLast());
        assertTrue(merged.answered().isEmpty(), "nothing finished: the orchestrator fails the review");
        assertEquals(List.of(new FailedAgent("security", MergeWorker.RECONCILE_UNREADABLE)), merged.result().failedAgents());
    }

    @Test
    void aDatabaseFaultIsRetriedNotFailed() {
        MergeWorker worker = workerFailingWith(new IllegalStateException("TEST comment_idempotency payload read failed"));

        assertThrows(IllegalStateException.class, () -> worker.merge(MERGE));
        assertTrue(emitted.isEmpty(), "nothing emitted: the fan-out sends the merge again");
    }
}
