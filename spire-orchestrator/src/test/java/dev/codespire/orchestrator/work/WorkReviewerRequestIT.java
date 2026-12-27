package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** A forge that refuses to ask the reviewer: the operator sees why, and the factory asks again. */
@QuarkusTest
@TestSecurity(user = "TEST-review-admin", roles = "spire-admin")
class WorkReviewerRequestIT extends WorkReviewChecksFixture {

    @Inject WorkReviewerRequests reviewerRequests;

    private String requests() {
        return pulls() + "/requested_reviewers";
    }

    private void refuses() {
        forge.stubFor(post(urlEqualTo(requests())).willReturn(aResponse().withStatus(422)
                .withBody("{\"message\":\"Reviews may only be requested from collaborators.\"}")));
    }

    private void accepts() {
        forge.stubFor(post(urlEqualTo(requests())).willReturn(aResponse()
                .withStatus(201).withBody("{\"requested_reviewers\":[{\"login\":\"TEST-reviewer\"}]}")));
    }

    private void asked(int times) {
        forge.verify(times, postRequestedFor(urlEqualTo(requests())));
    }

    private void refusalIsOld(String id) throws Exception {
        execute("UPDATE work_activity_receipt SET created_at=now()-interval '11 minutes' WHERE work_item_id=? AND delivery_id LIKE 'reviewer-request:%'", id);
    }

    private long receipts(String id, String outcome) throws Exception {
        return count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND delivery_id LIKE 'reviewer-request:%' AND outcome=?", id, outcome);
    }

    @Test
    void aRefusalIsShownAndAskedAgainUntilTheForgeAccepts() throws Exception {
        refuses();
        String id = delivered(61);
        observer.advance(id);
        observer.advance(id);
        assertEquals("reviewer_not_collaborator", store.load(id).reason());
        assertEquals("active", store.load(id).workflowStatus());
        asked(1);

        refusalIsOld(id);
        observer.advance(id);
        observer.advance(id);
        asked(2);
        assertEquals("reviewer_not_collaborator", store.load(id).reason());

        accepts();
        refusalIsOld(id);
        observer.advance(id);
        assertEquals("review_result_pending", store.load(id).reason());
        assertEquals(1, receipts(id, "reviewer_requested"));
        assertEquals(0, receipts(id, "reviewer_request_refused:reviewer_not_collaborator"));
        refusalIsOld(id);
        observer.advance(id);
        asked(3);
    }

    /** GitHub answers 201 for a login it does not know, and lists nobody. */
    @Test
    void aReviewerThatTheForgeDidNotAddIsShownAndAskedAgain() throws Exception {
        forge.stubFor(post(urlEqualTo(requests())).willReturn(aResponse().withStatus(201).withBody("{\"requested_reviewers\":[]}")));
        String id = delivered(61);
        observer.advance(id);
        observer.advance(id);
        assertEquals("reviewer_not_added", store.load(id).reason());
        assertEquals(0, receipts(id, "reviewer_requested"));
        asked(1);

        accepts();
        refusalIsOld(id);
        observer.advance(id);
        asked(2);
        assertEquals("review_result_pending", store.load(id).reason());
    }

    /** The webhook of the pull request can start the review without the request. */
    @Test
    void aReviewThatStartedAnywayHidesTheRefusal() throws Exception {
        refuses();
        String id = delivered(61);
        observer.advance(id);
        reviewResult(id);
        execute("UPDATE review_status SET status='reviewing',last_posted_commit=NULL WHERE review_id=?", review);
        observer.advance(id);
        assertEquals("review_in_progress", store.load(id).reason());
    }

    @Test
    void aRefusalAfterContinueIsAskedAgainToo() throws Exception {
        String id = delivered(61);
        takenOverAndContinued(id, HEAD);
        refuses();
        observer.advance(id);
        observer.advance(id);
        assertEquals("reviewer_not_collaborator", store.load(id).reason());
        asked(1);
        accepts();
        refusalIsOld(id);
        observer.advance(id);
        asked(2);
        assertEquals("review_result_pending", store.load(id).reason());
    }

    /** Nothing was registered, so a push can come between a refusal and the next request. */
    @Test
    void aBranchThatMovedBeforeTheNextRequestIsHandedOver() throws Exception {
        String id = refusedAfterContinue();
        tip(id, MOVED);
        accepts();
        refusalIsOld(id);
        observer.advance(id);
        assertEquals("review_fix_head_moved", store.load(id).reason());
        assertEquals("awaiting_input", store.load(id).workflowStatus());
        asked(1);
    }

    @Test
    void whileTheBranchCannotBeReadNobodyIsAskedAndItIsReadAfterAPause() throws Exception {
        String id = refusedAfterContinue();
        Instant start = Instant.now();
        clockAt(start);
        forge.stubFor(get(urlPathMatching("/repos/" + scope + "/branches/.+")).willReturn(aResponse().withStatus(404)));
        refusalIsOld(id);
        observer.advance(id);
        int reads = branchReads();
        observer.advance(id);
        assertEquals(reads, branchReads());
        assertEquals("review_request_pending", store.load(id).reason());
        asked(1);

        tip(id, HEAD);
        accepts();
        now.set(start.plus(WorkContinuedReview.READ_PAUSE).plusSeconds(1));
        observer.advance(id);
        asked(2);
    }

    private String refusedAfterContinue() throws Exception {
        String id = delivered(61);
        takenOverAndContinued(id, HEAD);
        refuses();
        observer.advance(id);
        observer.advance(id);
        assertEquals("reviewer_not_collaborator", store.load(id).reason());
        asked(1);
        return id;
    }

    /** Only the owner of the claim may ask, so only the owner reads the branch, and never before it has the claim. */
    @Test
    void aTryOfAnotherInstanceIsLeftAloneAndTheNextOwnerReadsTheBranch() throws Exception {
        String id = refusedAfterContinue();
        execute("UPDATE work_activity_receipt SET outcome='reviewer_request_asking:TEST', created_at=now()"
                + " WHERE work_item_id=? AND delivery_id LIKE 'reviewer-request:%'", id);
        tip(id, MOVED);
        int reads = branchReads();
        observer.advance(id);
        assertEquals(reads, branchReads());
        assertEquals("active", store.load(id).workflowStatus());

        execute("DELETE FROM work_activity_receipt WHERE work_item_id=? AND delivery_id LIKE 'reviewer-request:%'", id);
        observer.advance(id);
        assertEquals("review_fix_head_moved", store.load(id).reason());
        asked(1);
    }

    @Test
    void theLastLookIsMadeUnderTheClaimAndANoGivesItBack() throws Exception {
        String id = oldRefusal();
        List<Boolean> claimed = new ArrayList<>();
        assertFalse(reviewerRequests.ensure(store.load(id), 0, () -> {
            claimed.add(reviewerRequests.refusal(store.load(id)).isEmpty());
            return false;
        }));
        assertEquals(List.of(true), claimed, "the claim has replaced the old refusal");
        assertEquals(0, count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND delivery_id LIKE 'reviewer-request:%'", id));
        asked(1);
    }

    /** The reason of the last answer is old news once a newer request got none. */
    @Test
    void aRequestWithoutAnAnswerEndsTheOldRefusal() throws Exception {
        refuses();
        String id = delivered(61);
        observer.advance(id);
        observer.advance(id);
        assertEquals("reviewer_not_collaborator", store.load(id).reason());
        refusalIsOld(id);
        forge.stubFor(post(urlEqualTo(requests())).willReturn(aResponse().withStatus(503)));
        observer.advance(id);
        assertEquals("review_result_pending", store.load(id).reason());
        asked(2);
        observer.advance(id);
        asked(3);
    }

    /** Two instances see the same old refusal, and one of them asks. */
    @Test
    void onlyOneInstanceAsksAtATime() throws Exception {
        String id = oldRefusal();
        CompletableFuture<Void> other = slowRefusal(id);
        reviewerRequests.ensure(store.load(id), 0, () -> true);
        other.get(30, TimeUnit.SECONDS);
        asked(2);
        assertEquals(1, receipts(id, "reviewer_request_refused:reviewer_not_collaborator"));
    }

    @Test
    void aLateRefusalNeverReplacesAnAcceptedRequest() throws Exception {
        String id = oldRefusal();
        CompletableFuture<Void> late = slowRefusal(id);
        execute("UPDATE work_activity_receipt SET outcome='reviewer_requested', created_at='1970-01-01T00:00:00Z'"
                + " WHERE work_item_id=? AND delivery_id LIKE 'reviewer-request:%'", id);
        late.get(30, TimeUnit.SECONDS);
        assertEquals(1, count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=?"
                + " AND outcome='reviewer_requested' AND created_at='1970-01-01T00:00:00Z'", id));
    }

    private String oldRefusal() throws Exception {
        refuses();
        String id = delivered(61);
        observer.advance(id);
        asked(1);
        refusalIsOld(id);
        return id;
    }

    /** Another instance asks, and the forge has not answered it yet when this returns. */
    private CompletableFuture<Void> slowRefusal(String id) throws Exception {
        forge.stubFor(post(urlEqualTo(requests())).willReturn(aResponse().withStatus(422).withFixedDelay(2000)
                .withBody("{\"message\":\"Reviews may only be requested from collaborators.\"}")));
        WorkItemEvent item = store.load(id);
        CompletableFuture<Void> other = CompletableFuture.runAsync(() -> reviewerRequests.ensure(item, 0, () -> true));
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        while (count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND outcome LIKE 'reviewer_request_asking:%'", id) == 0) {
            assertTrue(System.nanoTime() < deadline, "the other instance never claimed the request");
            Thread.sleep(20);
        }
        return other;
    }

    /** The new round was posted, so the request is only noise, also while its findings wait for a person. */
    @Test
    void nobodyIsAskedAfterTheRoundOfContinueWasPosted() throws Exception {
        String id = delivered(61, "autonomous-land-review-approve");
        takenOverAndContinued(id, HEAD);
        approve(id);
        refuses();
        observer.advance(id);
        asked(1);
        reviewedAt(id, HEAD, blocker("TEST-blocker"));
        observer.advance(id);
        assertEquals("review_blockers_open", store.load(id).reason());

        refusalIsOld(id);
        observer.advance(id);
        asked(1);
        assertEquals("review_blockers_open", store.load(id).reason());
    }
}
