package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** Continue saves the head, and the approval of the review can come much later. */
@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = "spire-admin")
class WorkResumedReviewHeadIT extends WorkContinuedLandFixture {

    private String waitingForReviewApproval() throws Exception {
        String id = delivered(61, "autonomous-land-review-approve");
        control.suspend(id, "scm", "TEST-takeover", "900123", HEAD);
        tip(id, HEAD);
        var preview = previews.preview(id);
        var request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE, preview.revision(), preview.binding(), "TEST-ready");
        assertEquals(200, control.resume(id, "TEST-admin", request).status());
        assertEquals("waiting_approval", store.load(id).workflowStatus());
        return id;
    }

    private void startedRounds(String id, int rounds) throws Exception {
        assertEquals(rounds, count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND delivery_id LIKE 'resume-review:%'", id));
        forge.verify(rounds, postRequestedFor(urlEqualTo(pulls() + "/requested_reviewers")));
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
    void aBranchThatCannotBeReadStartsNoRoundAndIsReadAgain() throws Exception {
        String id = waitingForReviewApproval();
        forge.stubFor(get(urlPathMatching("/repos/" + scope + "/branches/.+")).willReturn(aResponse().withStatus(404)));
        approve(id);
        observer.advance(id);
        assertEquals("active", store.load(id).workflowStatus());
        assertEquals("review_request_pending", store.load(id).reason());
        startedRounds(id, 0);
        tip(id, HEAD);
        observer.advance(id);
        startedRounds(id, 1);
    }
}
