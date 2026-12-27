package dev.codespire.orchestrator.work;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** A forge that refuses to ask the reviewer: the operator sees why, and the factory asks again. */
@QuarkusTest
@TestSecurity(user = "TEST-review-admin", roles = "spire-admin")
class WorkReviewerRequestIT extends WorkReviewChecksFixture {

    private String requests() {
        return pulls() + "/requested_reviewers";
    }

    private void refuses() {
        forge.stubFor(post(urlEqualTo(requests())).willReturn(aResponse().withStatus(422)
                .withBody("{\"message\":\"Reviews may only be requested from collaborators.\"}")));
    }

    private void accepts() {
        forge.stubFor(post(urlEqualTo(requests())).willReturn(aResponse().withStatus(201).withBody("{}")));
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
        control.suspend(id, "scm", "TEST-takeover", "900123", HEAD);
        tip(id, HEAD);
        WorkResumePreview.Preview preview = previews.preview(id);
        WorkItemControl.ResumeRequest request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE, preview.revision(), preview.binding(), "TEST-ready");
        assertEquals(200, control.resume(id, "TEST-admin", request).status());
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

    /** The new round was posted, so the request is only noise, also while its findings wait for a person. */
    @Test
    void nobodyIsAskedAfterTheRoundOfContinueWasPosted() throws Exception {
        String id = delivered(61, "autonomous-land-review-approve");
        control.suspend(id, "scm", "TEST-takeover", "900123", HEAD);
        tip(id, HEAD);
        WorkResumePreview.Preview preview = previews.preview(id);
        WorkItemControl.ResumeRequest request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE,
                preview.revision(), preview.binding(), "TEST-ready");
        assertEquals(200, control.resume(id, "TEST-admin", request).status());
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
