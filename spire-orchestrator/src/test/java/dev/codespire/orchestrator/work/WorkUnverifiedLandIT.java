package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkGate;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/** A person's commit that Continue took over at review: the factory never verified it, so a check must have succeeded on it. */
@QuarkusTest
@TestSecurity(user = "TEST-land-admin", roles = "spire-admin")
class WorkUnverifiedLandIT extends WorkReviewChecksFixture {

    /** Continued at review on the person's commit, reviewed clean there, and waiting at the ordinary land gate. */
    private String personsCommitAtLandGate() throws Exception {
        String id = delivered(61);
        control.suspend(id, "scm", "TEST-takeover", "900123", MOVED);
        tip(id, MOVED);
        var preview = previews.preview(id);
        var request = new WorkItemControl.ResumeRequest(ResumeOptions.Choice.CONTINUE, preview.revision(), preview.binding(), "TEST-adopt");
        assertEquals(200, control.resume(id, "TEST-admin", request).status());
        observer.advance(id);
        reviewedAt(id, MOVED);
        observer.advance(id);
        var item = store.load(id);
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
        var refused = answer(gate);
        assertEquals(503, refused.status());
        assertEquals("land_read_failed", refused.reason());
        assertEquals(gate, store.load(id).gate());
    }
}
