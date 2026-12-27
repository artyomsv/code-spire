package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.time.Instant;
import java.util.List;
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
        control.suspend(id, "scm", "TEST-takeover", "900123", HEAD);
        tip(id, HEAD);
        WorkResumePreview.Preview preview = previews.preview(id);
        WorkItemControl.ResumeRequest request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE, preview.revision(), preview.binding(), "TEST-ready");
        assertEquals(200, control.resume(id, "TEST-admin", request).status());
        assertEquals("waiting_approval", store.load(id).workflowStatus());
        return id;
    }

    private void startedRounds(String id, int rounds) throws Exception {
        assertEquals(rounds, count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND delivery_id LIKE 'resume-review:%'", id));
        forge.verify(rounds, postRequestedFor(urlEqualTo(pulls() + "/requested_reviewers")));
    }

    private int branchReads() {
        return forge.countRequestsMatching(getRequestedFor(urlPathMatching("/repos/" + scope + "/branches/.+")).build()).getCount();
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

    /** The branch is read before the round lock, so a push can be registered while this attempt waits for the lock. */
    @Test
    void aPushThatWasRegisteredAfterTheReadStartsNoRoundAtTheOldHead() throws Exception {
        String id = waitingForReviewApproval();
        review = ReviewIds.reviewId(sources.get(source).orElseThrow().repository(), 901);
        approve(id);
        QuarkusMock.installMockForType(new ReviewRoundLock() {
            @Override
            public <T> T holding(String reviewId, Supplier<T> work) {
                if (events.load(review).isEmpty()) events.append(review, 0, List.of(
                        EventEnvelope.domain(review, 0, review, null, new DomainEvent.ReviewRequested(MOVED, "TEST-push"))));
                return work.get();
            }
        }, ReviewRoundLock.class);
        observer.advance(id);
        startedRounds(id, 0);
        assertEquals("review_request_pending", store.load(id).reason());

        tip(id, MOVED);
        observer.advance(id);
        assertEquals("review_fix_head_moved", store.load(id).reason());
        startedRounds(id, 0);
    }
}
