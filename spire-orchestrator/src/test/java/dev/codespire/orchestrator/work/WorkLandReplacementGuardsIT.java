package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.*;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user = "TEST-land-admin", roles = "spire-admin")
class WorkLandReplacementGuardsIT extends WorkContinuedLandFixture {
    private WorkItemEvent stale() throws Exception {
        String id = atLandGate();
        addUnusedMapping();
        openAt(HEAD, "clean", "success");
        return store.load(id);
    }

    private WorkItemTransitions.Outcome answer(WorkGate gate) {
        return transitions.answer(gate.id(), gate.version(), "TEST-stale", true, null, "TEST-admin");
    }

    private void refused(WorkItemEvent item, String reason) {
        assertEquals(reason, answer(item.gate()).reason());
        assertEquals(item.gate(), store.load(item.workItemId()).gate());
        assertEquals(0, merges());
    }

    private void retarget() {
        String pull = pullJson("open", false, HEAD, "clean", null).replace("main", "TEST-other-base");
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(pull)));
    }

    @ParameterizedTest
    @ValueSource(strings = {"success", "failure"})
    void retargetingBlocksReplacementAndSubsequentMergeOrRepair(String checkState) throws Exception {
        WorkItemEvent item = stale();
        String id = item.workItemId();
        retarget();
        refused(item, "land_head_moved");
        openAt(HEAD, "clean", "success");
        assertEquals("policy_changed_requires_new_decision", answer(item.gate()).reason());
        retarget();
        refused(store.load(id), "land_head_moved");
        openAt(HEAD, "clean", "success");
        approve(id);
        long repairs = store.load(id).progress().repairs();
        retarget();
        checks(HEAD, checkState);
        land.drain();
        handed(id, "land_head_moved");
        assertEquals(repairs, store.load(id).progress().repairs());
        assertEquals(0, fixes(id));
        assertEquals(0, merges());
    }

    @Test
    void lateSpendHandsOffInsteadOfOpeningAnUnusableGate() throws Exception {
        WorkItemEvent item = stale();
        String id = item.workItemId();
        WorkProgress spent = item.progress().account(0, 0, item.policy().limits().maxCallsPerItem());
        append(id, WorkItemLifecycle.state(item, item.workflowStatus(), item.reason(), "LATE_DRAFT_RESULT", item.gate(), spent));
        assertEquals("policy_changed_requires_new_decision", answer(item.gate()).reason());
        WorkItemEvent next = store.load(id);
        assertEquals("LAND_HANDED", next.milestone());
        assertEquals("land_item_limit_reached", next.reason());
        assertNull(next.gate());
        assertEquals(spent.reserve(false), next.progress());
        assertEquals(0, merges());
    }

    @Test
    void unavailableLandCapabilityKeepsTheOldGate() throws Exception {
        WorkItemEvent item = stale();
        int revision = store.history(item.workItemId()).size();
        QuarkusMock.installMockForType(new WorkPhaseCapability() {
            @Override boolean explicitLand(WorkItemEvent current) { return false; }
        }, WorkPhaseCapability.class);
        refused(item, "land_capability_unavailable");
        assertEquals(revision, store.history(item.workItemId()).size());
    }

    @Test
    void verifiedBuildStillNeedsAnOpenUnmovedPullAndCurrentReview() throws Exception {
        WorkItemEvent item = stale();
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(aResponse().withStatus(404)));
        refused(item, "land_read_failed");
        openAt(MOVED, "clean", "success");
        refused(item, "land_head_moved");
        mergedBy("900123");
        refused(item, "land_head_moved");
        openAt(HEAD, "clean", "success");
        reviews.updateStatus(review, "reviewing");
        int revision = store.history(item.workItemId()).size();
        refused(item, "land_review_required");
        assertEquals(revision, store.history(item.workItemId()).size());
    }

    @Test
    void anInterveningAccountingEventInvalidatesTheRemoteRead() throws Exception {
        WorkItemEvent item = stale();
        QuarkusMock.installMockForType(new WorkLandReads() {
            @Override String answerFailure(WorkItemEvent reference, WorkSourceRegistry.Source source, AnswerRequirements requirements) {
                append(reference.workItemId(), WorkItemLifecycle.state(reference, reference.workflowStatus(), reference.reason(),
                        "LATE_BUILD_RESULT", reference.gate(), reference.progress().account(1, 2, 3)));
                return null;
            }
            @Override boolean reviewed(java.sql.Connection c, WorkItemEvent reference) { return true; }
        }, WorkLandReads.class);
        refused(item, "work_item_changed");
        assertEquals(item.progress().calls() + 3, store.load(item.workItemId()).progress().calls());
    }

    @Test
    void aPendingHandMergePreventsReplacement() throws Exception {
        WorkItemEvent item = stale();
        executeWith("INSERT INTO work_land_observation(work_item_id,generation,pr_number,delivery_id,reason) VALUES (?,?,901,?,?)",
                item.workItemId(), item.generation(), "TEST-pending", "merge_not_confirmed");
        refused(item, "readmission_merge_unconfirmed");
    }

    @Test
    void uncertainMergeFromThePreviousAttemptPreventsReplacement() throws Exception {
        String id = approved();
        openAt(HEAD, "blocked", null);
        land.drain();
        handed(id, "land_blocked");
        assertEquals(200, control.retryLand(new WorkItemControl.LandRequest(id, store.history(id).size(),
                "TEST-admin", "TEST-retry")).status());
        addUnusedMapping();
        execute("UPDATE work_land_effect SET state='uncertain' WHERE work_item_id=?", id);
        refused(store.load(id), "readmission_merge_unconfirmed");
    }

    @Test
    void continuedLandWithoutControlCannotReplaceAStaleGate() throws Exception {
        String id = atLandGate();
        WorkItemEvent continued = continueLand(id, HEAD);
        addUnusedMapping();
        append(id, continued.controlled(null).withMilestone("TEST-control-lost"));
        List<EventEnvelope> history = store.history(id);
        WorkItemTransitions.Outcome outcome = answer(continued.gate());
        assertEquals(409, outcome.status());
        assertEquals("land_ownership_unconfirmed", outcome.reason());
        assertEquals(history, store.history(id));
        assertEquals(0, merges());
    }

    @Test
    void lostReservationCannotBeReacquiredByAnswering() throws Exception {
        WorkItemEvent item = stale();
        append(item.workItemId(), WorkItemLifecycle.state(item, item.workflowStatus(), item.reason(), "TEST-release",
                item.gate(), item.progress().reserve(false)));
        refused(item, "land_ownership_unconfirmed");
        assertFalse(store.load(item.workItemId()).progress().reserved());
    }

    @Test
    void anExecutionChangeOnTheSameHeadIsNotAFreshnessConflict() throws Exception {
        WorkItemEvent item = stale();
        WorkExecution changed = item.progress().execution().reviewed("TEST-other-review");
        append(item.workItemId(), WorkItemLifecycle.state(item, item.workflowStatus(), item.reason(), "TEST-execution",
                item.gate(), item.progress().withExecution(changed)));
        assertEquals("item_changed_requires_new_decision", answer(item.gate()).reason());
        assertEquals("stopped", store.load(item.workItemId()).workflowStatus());
        assertEquals(0, merges());
    }

    @Test
    void trackerMustStillBeAllowedAndInItsActivityInterval() throws Exception {
        WorkItemEvent item = stale();
        WorkGate gate = item.gate();
        ResolveGate command = new ResolveGate(gate.id(), gate.version(), "TEST-ticket", true, null, "900123",
                ResolveGate.Channel.TRACKER, gate.generation(), HEAD);
        WorkActivityPoller.Interval ended = new WorkActivityPoller.Interval(UUID.randomUUID(), gate.openedAt());
        assertEquals("activity_interval_ended", transitions.answer(command, null, ended).reason());
        administration.removeActor(source, "900123", gate.authority().sourceRevision());
        assertEquals(403, transitions.answer(command).status());
        assertEquals(gate, store.load(item.workItemId()).gate());
    }

    @Test
    void changedPreparationArtifactTakesPriorityOverPolicy() throws Exception {
        WorkItemEvent item = stale();
        stubArtifact(71, 57001, "TEST-edited");
        assertEquals(WorkGateEvidence.ARTIFACTS, answer(item.gate()).reason());
        assertEquals("SUPERSEDED", store.load(item.workItemId()).gate().state());
        assertEquals(0, merges());
    }

    @Test
    void continuedAutomaticPolicyStillNeedsExplicitConsentAfterReplacement() throws Exception {
        String id = delivered(61, "autonomous");
        reviewResult(id);
        observer.advance(id);
        WorkItemEvent resumed = continueLand(id, HEAD);
        addUnusedMapping();
        assertEquals("policy_changed_requires_new_decision", answer(resumed.gate()).reason());
        assertNotEquals(resumed.gate().id(), store.load(id).gate().id());
        assertEquals("waiting_approval", store.load(id).workflowStatus());
        assertEquals(0, count("SELECT count(*) FROM work_land_effect WHERE work_item_id=?", id));
    }

    @Test
    void rejectionStillEndsLand() throws Exception {
        WorkItemEvent item = stale();
        WorkGate gate = item.gate();
        assertEquals(200, transitions.answer(gate.id(), gate.version(), "TEST-no", false, null, "TEST-admin").status());
        assertEquals("REJECTED", store.load(item.workItemId()).gate().state());
        assertEquals(0, merges());
    }

    @Test
    void expiryWinsOverFreshness() throws Exception {
        WorkItemEvent item = stale();
        // Compare at the exact gate deadline. The sweep fixture truncates to database microseconds.
        QuarkusMock.installMockForType(new WorkClock() {
            @Override public Instant now() { return item.gate().expiresAt(); }
        }, WorkClock.class);
        assertEquals("gate_expired", answer(item.gate()).reason());
        assertEquals("EXPIRED", store.load(item.workItemId()).gate().state());
    }

    @Test
    void takeoverPreventsReplacementAndContinueStillChecksTargetAndChecks() throws Exception {
        WorkItemEvent item = stale();
        String id = item.workItemId();
        WorkItemEvent continued = continueLand(id, HEAD);
        assertEquals(409, answer(item.gate()).status());
        addUnusedMapping();
        stubBranch(continued.control().branch(), MOVED);
        refused(continued, "land_head_moved");
        tip(id, HEAD);
        checks(HEAD, "pending");
        refused(continued, "land_checks_required");
        checks(HEAD, "success");
        assertEquals("policy_changed_requires_new_decision", answer(continued.gate()).reason());
        assertNotEquals(continued.gate().id(), store.load(id).gate().id());
        assertEquals("waiting_approval", store.load(id).workflowStatus());
    }
}
