package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import dev.codespire.orchestrator.lifecycle.InMemoryReviewLifecycle;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.pipeline.CommandsEmitter;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** Continue saves the head, and the approval of the review can come much later. */
@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = "spire-admin")
class WorkResumedReviewHeadIT extends WorkReviewChecksFixture {

    private String waitingForReviewApproval() throws Exception {
        String id = delivered(61, "autonomous-land-review-approve");
        takenOverAndContinued(id, HEAD);
        assertEquals("waiting_approval", store.load(id).workflowStatus());
        return id;
    }

    private void startedRounds(String id, int rounds) throws Exception {
        assertEquals(rounds, count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND delivery_id LIKE 'resume-review:%'", id));
        forge.verify(rounds, postRequestedFor(urlEqualTo(pulls() + "/requested_reviewers")));
    }

    @Test
    void staleReviewPermissionOnDeliveryCannotAdvanceToLand() throws Exception {
        String id = deliverToReview(61, "autonomous-land-review-approve");
        WorkItemEvent waiting = store.load(id);
        assertEquals(HEAD, waiting.progress().execution().head());
        assertEquals(waiting.preparation().binding(), waiting.gate().artifact());
        reviewResult(id);
        assertStaleApprovalStops(id, "review");
        observer.advance(id);
        assertEquals("stopped", store.load(id).workflowStatus());
    }

    @Test
    void staleReviewPermissionAfterContinueStartsNoRound() throws Exception {
        String id = waitingForReviewApproval();
        WorkItemEvent waiting = store.load(id);
        assertEquals(HEAD, waiting.progress().execution().head());
        assertEquals(waiting.preparation().binding(), waiting.gate().artifact());
        assertStaleApprovalStops(id, "review");
        observer.advance(id);
        startedRounds(id, 0);
    }

    @Test
    void aBranchThatMovedDuringTheWaitIsHandedOverAndNotReviewedAtTheOldHead() throws Exception {
        String id = waitingForReviewApproval();
        tip(id, MOVED);
        approve(id);
        observer.advance(id);
        WorkItemEvent item = store.load(id);
        assertEquals("review", item.phase());
        assertEquals("awaiting_input", item.workflowStatus());
        assertEquals("review_fix_head_moved", item.reason());
        assertEquals(HEAD, item.progress().execution().head(), "nobody adopted the new head");
        startedRounds(id, 0);
    }

    @Test
    void aBranchThatCannotBeReadStartsNoRoundAndIsReadAgainAfterAPause() throws Exception {
        String id = waitingForReviewApproval();
        Instant start = Instant.now();
        clockAt(start);
        forge.stubFor(get(urlPathMatching("/repos/" + scope + "/branches/.+")).willReturn(aResponse().withStatus(404)));
        approve(id);
        observer.advance(id);
        assertEquals("active", store.load(id).workflowStatus());
        assertEquals("review_request_pending", store.load(id).reason());
        startedRounds(id, 0);

        tip(id, HEAD);
        int reads = branchReads();
        observer.advance(id);
        assertEquals(reads, branchReads(), "the sweep comes every few seconds");
        startedRounds(id, 0);
        now.set(start.plus(WorkContinuedReview.READ_PAUSE).plusSeconds(1));
        observer.advance(id);
        assertTrue(branchReads() > reads);
        startedRounds(id, 1);
    }

    @Test
    void aPullRequestThatIsNotOpenAsksTheForgeNothing() throws Exception {
        String id = waitingForReviewApproval();
        reviewedAt(id, HEAD);
        execute("UPDATE review_status SET pr_state='MERGED' WHERE review_id=?", review);
        approve(id);
        int reads = branchReads();
        observer.advance(id);
        assertEquals(reads, branchReads());
        assertEquals("review_request_pending", store.load(id).reason());
        startedRounds(id, 0);
    }

    /** The webhook of an immediate review takes no round lock, so it can win after the last comparison. */
    @Test
    void aPushAdmittedJustBeforeTheForcedRoundKeepsItsReview() throws Exception {
        String id = waitingForReviewApproval();
        reviewedAt(id, HEAD);
        approve(id);
        List<ActionCommand> sent = recordedCommands();
        QuarkusMock.installMockForType(new WorkerCredentials() {
            @Override
            public Optional<String> packForReview(String reviewId) {
                admit(MOVED); // after the last comparison of the item, and before the forced round is appended
                return Optional.of("TEST-packed");
            }
        }, WorkerCredentials.class);
        observer.advance(id);
        assertEquals(List.of(HEAD, MOVED), admittedCommits());
        assertTrue(sent.isEmpty(), sent.toString());
        startedRounds(id, 0);
        assertEquals("review_request_pending", store.load(id).reason());

        tip(id, MOVED);
        observer.advance(id);
        assertEquals("review_fix_head_moved", store.load(id).reason());
    }

    /** A webhook claims the row, admits its round and only then writes the header. */
    @Test
    void aRegistrationThatIsHalfDoneIsWaitedFor() throws Exception {
        String id = waitingForReviewApproval();
        approve(id);
        List<ActionCommand> sent = recordedCommands();
        RepoRef repo = sources.get(source).orElseThrow().repository();
        review = ReviewIds.reviewId(repo, 901);
        assertTrue(reviews.claimRepository(review, repository, repo, 901));
        admit(HEAD);
        int reads = branchReads();
        observer.advance(id);
        assertEquals("review_request_pending", store.load(id).reason());
        assertEquals(reads, branchReads());
        assertEquals(List.of(HEAD), admittedCommits());
        startedRounds(id, 0);

        registered(id, HEAD);
        observer.advance(id);
        startedRounds(id, 1);
        assertEquals(List.of(HEAD, HEAD), admittedCommits());
        assertEquals(1, sent.size());
        assertEquals(1, count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND delivery_id LIKE 'resume-review:%' AND outcome='2'", id));
    }

    private List<ActionCommand> recordedCommands() {
        List<ActionCommand> sent = new ArrayList<>();
        QuarkusMock.installMockForType(new InMemoryReviewLifecycle(state -> { }).using(events), ReviewLifecycleService.class);
        QuarkusMock.installMockForType(new CommandsEmitter() {
            @Override
            public void emit(ActionCommand command) {
                sent.add(command);
            }
        }, CommandsEmitter.class);
        return sent;
    }

    private void admit(String head) {
        int next = events.load(review).size();
        events.append(review, next, List.of(
                EventEnvelope.domain(review, next, review, null, new DomainEvent.ReviewRequested(head, "TEST-push"))));
    }

    private List<String> admittedCommits() {
        return events.load(review).stream().map(EventEnvelope::payload)
                .filter(DomainEvent.ReviewRequested.class::isInstance)
                .map(event -> ((DomainEvent.ReviewRequested) event).commit()).toList();
    }

    /** The header of round 1, at {@code head}. */
    private void registered(String id, String head) {
        WorkExecution execution = store.load(id).progress().execution();
        FactoryRunProjection.RunView run = runs.find(execution.runId()).orElseThrow();
        RepoRef repo = sources.get(source).orElseThrow().repository();
        reviews.claimRepository(review, repository, repo, 901);
        reviews.registerRunHeader(new ReviewProjection.RunHeader(review, 1, repo, 901, "TEST work", "TEST author",
                "900123", run.branch(), run.baseBranch(), head, execution.pullRequest().url(), "github"));
    }

    /** The branch is read before the round lock, so a push can be registered while this attempt waits for the lock. */
    @Test
    void aPushThatWasRegisteredAfterTheReadStartsNoRoundAtTheOldHead() throws Exception {
        String id = waitingForReviewApproval();
        review = ReviewIds.reviewId(sources.get(source).orElseThrow().repository(), 901);
        approve(id);
        QuarkusMock.installMockForType(new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                if (events.load(review).isEmpty()) admit(MOVED);
                return work.get();
            }
        }, ReviewRoundLock.class);
        observer.advance(id);
        startedRounds(id, 0);
        assertEquals("review_request_pending", store.load(id).reason());

        registered(id, MOVED);
        tip(id, MOVED);
        observer.advance(id);
        assertEquals("review_fix_head_moved", store.load(id).reason());
        startedRounds(id, 0);
    }
}
