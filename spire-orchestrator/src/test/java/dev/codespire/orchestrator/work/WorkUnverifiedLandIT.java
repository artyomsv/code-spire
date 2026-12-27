package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** A person's commit that Continue took over at review: the factory never verified it, so a check must have succeeded on it. */
@QuarkusTest
@TestSecurity(user = "TEST-land-admin", roles = "spire-admin")
class WorkUnverifiedLandIT extends WorkReviewChecksFixture {

    /** Continued at review on the person's commit. Its review was asked for and has not come. */
    private String personsCommitAtReview() throws Exception {
        String id = delivered(61);
        control.suspend(id, "scm", "TEST-takeover", "900123", MOVED);
        tip(id, MOVED);
        WorkResumePreview.Preview preview = previews.preview(id);
        WorkItemControl.ResumeRequest request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE, preview.revision(), preview.binding(), "TEST-adopt");
        assertEquals(200, control.resume(id, "TEST-admin", request).status());
        observer.advance(id);
        return id;
    }

    /** Reviewed clean there, and waiting at the ordinary land gate. */
    private String personsCommitAtLandGate() throws Exception {
        String id = personsCommitAtReview();
        reviewedAt(id, MOVED);
        observer.advance(id);
        WorkItemEvent item = store.load(id);
        assertEquals("land", item.phase(), item.reason());
        assertEquals("waiting_approval", item.workflowStatus(), item.reason());
        assertEquals(MOVED, item.gate().artifact());
        assertFalse(item.progress().execution().deliverable());
        assertFalse(WorkContinuedLand.continued(store.history(id)), "the ordinary land gate");
        return id;
    }

    private WorkItemTransitions.Outcome answer(WorkGate gate) {
        return transitions.answer(gate.id(), gate.version(), "TEST-land", true, null, "TEST-land-admin");
    }

    /** The dispatch of the fix replaced the item's control with this run, and the run then failed. */
    private void failed(String id, RunCommand.ExecuteWorkRun fix) {
        WorkItemEvent item = store.load(id);
        assertEquals(fix.runId(), item.control().runId());
        assertNotEquals(fix.runId(), item.progress().execution().runId());
        saga.on(new RunResult.RunFailed(fix.runId(), "AGENT_FAILED", "TEST-agent failure", false, Map.of("INPUT", 1L), List.of()));
    }

    private void approvedAndLanded(String id) throws Exception {
        assertEquals("land", store.load(id).phase(), store.load(id).reason());
        assertEquals(MOVED, store.load(id).gate().artifact());
        checks(MOVED, null);
        assertEquals("land_checks_required", answer(store.load(id).gate()).reason());
        checks(MOVED, "success");
        merge(merged());
        branchAt(MOVED, 204);
        approve(id);
        land.drain();
        landed(id);
        assertEquals(1, merges());
    }

    @Test
    void afterAFailedLandFixTheRetriedLandCanBeApproved() throws Exception {
        String id = personsCommitAtLandGate();
        checks(MOVED, "failure");
        approve(id);
        land.drain();
        failed(id, dispatchedFix());
        assertEquals("land_fix_run_failed", store.load(id).reason());
        checks(MOVED, "success");
        WorkItemTransitions.Outcome retried = control.retryLand(new WorkItemControl.LandRequest(id, store.history(id).size(),
                "TEST-land-admin", "TEST-retry land"));
        assertEquals(200, retried.status(), retried.reason());
        approvedAndLanded(id);
    }

    @Test
    void afterAFailedReviewFixACleanReviewCanBeLanded() throws Exception {
        String id = personsCommitAtReview();
        reviewedAt(id, MOVED, blocker("TEST-blocker"));
        observer.advance(id);
        failed(id, dispatchedFix());
        handedAtReview(id, "review_fix_run_failed", MOVED);
        reviewedAt(id, MOVED);
        WorkItemTransitions.Outcome rechecked = transitions.resume(id, store.history(id).size(), false);
        assertEquals(200, rechecked.status(), rechecked.reason());
        observer.advance(id);
        approvedAndLanded(id);
    }

    @Test
    void theApprovalNeedsACheckThatSucceeded() throws Exception {
        String id = personsCommitAtLandGate();
        WorkGate gate = store.load(id).gate();
        checks(MOVED, null);
        assertEquals("land_checks_required", answer(gate).reason());
        skippedCheck(MOVED);
        assertEquals("land_checks_required", answer(gate).reason());
        assertEquals(gate, store.load(id).gate(), "the decision stays open");

        checks(MOVED, "success");
        merge(merged());
        branchAt(MOVED, 204);
        approve(id);
        land.drain();
        landed(id);
        assertEquals(1, merges());
    }

    /** The approval is older than the merge, and a new run of the checks can be skipped meanwhile. */
    @Test
    void aSuccessThatIsGoneAtTheMergeHoldsItAndHandsOverAtTheEnd() throws Exception {
        String id = personsCommitAtLandGate();
        Instant start = Instant.now();
        clockAt(start);
        approve(id);
        skippedCheck(MOVED);
        merge(merged());
        land.drain();
        assertEquals("waiting_checks", effect(id, "state"));
        now.set(start.plus(Duration.ofHours(6)).plusSeconds(1));
        land.drain();
        assertEquals(0, merges());
        handed(id, "land_checks_timeout");
    }

    /** GitHub says clean while an optional check still runs. That is enough for a verified head only. */
    @Test
    void anApprovalMayComeWhileTheChecksRunAndTheMergeWaits() throws Exception {
        String id = personsCommitAtLandGate();
        checks(MOVED, "pending");
        approve(id);
        merge(merged());
        land.drain();
        assertEquals(0, merges());
        assertEquals("waiting_checks", effect(id, "state"));
    }

    /** A failed check is the sweep's to repair, as for every other head. */
    @Test
    void aFailedCheckStillAsksForARepair() throws Exception {
        String id = personsCommitAtLandGate();
        checks(MOVED, "failure");
        approve(id);
        land.drain();
        assertEquals(1, fixes(id));
        assertEquals(0, merges());
    }

    @Test
    void anUnreadablePullRequestLeavesTheDecisionOpen() throws Exception {
        String id = personsCommitAtLandGate();
        WorkGate gate = store.load(id).gate();
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(aResponse().withStatus(404)));
        WorkItemTransitions.Outcome refused = answer(gate);
        assertEquals(503, refused.status());
        assertEquals("land_read_failed", refused.reason());
        assertEquals(gate, store.load(id).gate());
    }
}
