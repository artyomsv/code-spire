package dev.codespire.orchestrator.work;

import com.github.tomakehurst.wiremock.stubbing.Scenario;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import org.junit.jupiter.api.Test;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user="TEST-land-admin",roles="spire-admin")
class WorkContinuedLandIT extends WorkContinuedLandFixture {
    @jakarta.inject.Inject dev.codespire.orchestrator.lifecycle.ReviewLifecycleService lifecycle;

    @Test void aNewReviewRoundOfTheSameHeadStopsTheApproval() throws Exception {
        String asked = atLandGate();
        var gate = continueLand(asked, HEAD).gate();
        startRound();
        var answer = transitions.answer(gate.id(), gate.version(), "TEST-early", true, null, "TEST-land-admin");
        assertEquals("land_review_required", answer.reason());
        assertEquals("OPEN", store.load(id).gate().state());
    }

    @Test void aNewReviewRoundAfterTheApprovalStopsTheMerge() throws Exception {
        String id = atLandGate();
        continueLand(id, HEAD);
        approve(id);
        startRound();
        land.drain();
        assertEquals(0, merges());
        assertEquals("land_policy_changed", store.load(id).reason());
    }

    /** The row still says completed, as after a delayed result of the round before. */
    private void startRound() {
        lifecycle.request(review, new dev.codespire.contract.command.RecordCommand.RequestReview(HEAD, "TEST-again", true));
        assertTrue(lifecycle.currentState(review).isReviewing());
    }

    @Test void anotherBranchAtTheSameCommitCannotReplaceTheDelivery() throws Exception {
        String id = atLandGate();
        control.suspend(id, "scm", "TEST-land-takeover", "900123", HEAD);
        tip(id, HEAD);
        var preview = previews.preview(id);
        assertTrue(preview.choices().getFirst().isAvailable());
        openAt(HEAD, "clean", "success"); // TEST-head instead of the recorded delivery branch
        var request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE,
                preview.revision(), preview.binding(), "TEST-continue land");
        assertEquals("pull_request_branch_changed", control.resume(id, "TEST-admin", request).reason());
        assertEquals("suspended", store.load(id).workflowStatus());
        assertEquals(0, merges());
    }

    @Test void continuedAutomaticLandWaitsForExplicitApproval() throws Exception {
        String id = delivered(61, "autonomous");
        reviewResult(id);
        observer.advance(id);
        WorkItemEvent resumed = continueLand(id, HEAD);
        assertEquals("waiting_approval", resumed.workflowStatus());
        assertEquals(HEAD, resumed.gate().artifact());
        assertEquals(0, count("SELECT count(*) FROM work_land_effect WHERE work_item_id=?", id));
        merge(merged());
        branchAt(HEAD, 204);
        approve(id);
        land.drain();
        landed(id);
        assertEquals(1, merges());
    }

    @Test void branchAheadOfPullRequestAlsoStopsDispatch() throws Exception {
        String id = atLandGate();
        var resumed = continueLand(id, HEAD);
        approve(id);
        stubBranch(resumed.control().branch(), MOVED);
        land.drain();
        assertEquals(0, merges());
        assertEquals("land_head_moved", store.load(id).reason());
    }

    @Test void pushAfterNewApprovalPreventsDispatch() throws Exception {
        String id = approved();
        var old = store.load(id);
        var resumed = continueLand(id, HEAD);
        assertNotEquals(old.gate().id(), resumed.gate().id());
        assertEquals("refused", effect(id, "state"));
        approve(id);
        tip(id, MOVED);
        land.drain();
        assertEquals(0, merges());
        assertEquals("land_head_moved", store.load(id).reason());
    }

    @Test void changedBranchCannotTriggerARepairAfterApproval() throws Exception {
        String id = atLandGate();
        var resumed = continueLand(id, HEAD);
        approve(id);
        openAt(HEAD, "dirty", "failure");
        land.drain();
        assertEquals("land_head_moved", store.load(id).reason());
        assertEquals(resumed.progress().runs(), store.load(id).progress().runs());
        assertEquals(0, fixes(id));
        assertEquals(0, merges());
    }

    @Test void retargetingDuringARefusedMergeCannotSupplyARepairBase() throws Exception {
        String id = atLandGate();
        var resumed = continueLand(id, HEAD);
        approve(id);
        String changed = pullJson("open", false, HEAD, "dirty", null)
                .replace("TEST-head", resumed.control().branch()).replace("\"main\"", "\"TEST-other-base\"");
        // A conflicting pull request makes the lander read the new base ref before it checks the target.
        String baseRef = "/repos/" + scope + "/git/ref/heads/TEST-other-base";
        forge.stubFor(get(urlPathEqualTo(baseRef)).willReturn(okJson("{\"object\":{\"sha\":\"" + BASE_NOW + "\"}}")));
        forge.stubFor(put(urlPathEqualTo(pulls() + "/merge")).inScenario("TEST-retarget")
                .whenScenarioStateIs(Scenario.STARTED).willSetStateTo("TEST-changed")
                .willReturn(aResponse().withStatus(405).withBody("{\"message\":\"TEST-conflict\"}")));
        forge.stubFor(get(urlPathEqualTo(pulls())).inScenario("TEST-retarget")
                .whenScenarioStateIs("TEST-changed").willReturn(okJson(changed)));

        land.drain();

        assertEquals(1, merges());
        forge.verify(1, getRequestedFor(urlPathEqualTo(baseRef)));
        assertEquals(resumed.progress().repairs(), store.load(id).progress().repairs());
        assertEquals("land_head_moved", store.load(id).reason());
        assertEquals(resumed.progress().runs(), store.load(id).progress().runs());
        assertEquals(0, fixes(id));
    }

    @Test void continuedAutomaticLandCanRetryAfterHandOff() throws Exception {
        String id = delivered(61, "autonomous");
        reviewResult(id);
        observer.advance(id);
        var resumed = continueLand(id, HEAD);
        approve(id);
        stubBranch(resumed.control().branch(), MOVED);
        land.drain();
        assertEquals("land_head_moved", store.load(id).reason());
        tip(id, HEAD);
        var result = control.retryLand(new WorkItemControl.LandRequest(id, store.history(id).size(),
                "TEST-land-admin", "TEST-retry"));
        assertEquals(200, result.status(), result.reason());
        var fresh = store.load(id).gate();
        assertNotEquals(resumed.gate().id(), fresh.id());
        assertEquals(HEAD, fresh.artifact());
        assertEquals("OPEN", fresh.state());
        assertEquals(0, merges());
    }
}
