package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.*;

/** Operator Recheck after a checks-left repair that produced no checkpoint. */
@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkReviewRecheckRefusalIT extends WorkReviewRecheckFixture {
    enum Blocker { MOVED_HEAD, PUSHED, RUNNING, PENDING_DELIVERY }

    @ParameterizedTest @EnumSource(Blocker.class)
    void refusesUnsafeRepair(Blocker blocker) throws Exception {
        String id = delivered(61);
        String run = noCheckpoint(id).runId();
        switch (blocker) {
            case MOVED_HEAD -> executeWith("UPDATE review_status SET commit_sha=? WHERE review_id=?", SECOND, review);
            case PUSHED -> execute("UPDATE factory_run SET pushed_ref='refs/heads/' || branch WHERE run_id=?", run);
            case RUNNING -> {
                String other = "run::github:TEST-WS/TEST-REPO:TEST-build-" + UUID.randomUUID() + ":1";
                assertTrue(runs.queued(new FactoryRunProjection.QueuedRun(other, "codex", "TEST-MODEL", "main",
                        HEAD, "TEST-branch", "TEST-bot", null), null, repository));
                executeWith("UPDATE factory_run SET work_item_id=?, status='running' WHERE run_id=?", id, other);
            }
            case PENDING_DELIVERY -> executeWith("""
                    UPDATE work_delivery_effect SET state='pending'
                     WHERE work_item_id=? AND run_id<>? AND state='delivered'
                    """, id, run);
        }
        refused(id, "review_fix_already_made", null);
    }

    @Test void aFreshManualFixKeepsItsPlace() throws Exception {
        String id = delivered(61);
        noCheckpoint(id);
        String manual = queueManualFix();
        try (var c = dataSource.getConnection()) {
            assertTrue(WorkReviewFixRows.manualFixHoldsNow(c, review));
        }
        refused(id, "review_fix_already_made", null);
        stillWaits(manual);
    }

    private String lastRepair() throws Exception {
        String id = delivered(61);
        repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM - 1);
        noCheckpoint(id);
        var item = store.load(id);
        assertEquals(WorkProgress.REPAIRS_PER_ITEM, item.progress().repairs());
        assertNull(item.progress().limitReached(item.policy().limits(), "review"));
        return id;
    }

    @Test void skippedReviewNeedsAnotherRepair() throws Exception {
        refusedLimit(lastRepair(), "maxRepairsPerItem");
    }

    @Test void authorizationPrecedesTheRepairLimitButFollowsReviewLimits() throws Exception {
        String id = lastRepair();
        queueManualFix();
        refused(id, "review_fix_already_made", null);
        cap(id, "maxCallsPerItem");
        refusedLimit(id, "maxCallsPerItem");
    }

    @Test void missingUsageStopsReviewBeforeCheckingTheFailureProof() throws Exception {
        String id = delivered(61);
        noCheckpoint(id, null);
        assertTrue(store.load(id).progress().usageUnknown());
        refusedLimit(id, "usage_unknown");
    }

    @ParameterizedTest
    @ValueSource(strings = {"maxRunsPerItem", "maxWallClockSeconds", "maxCostMillicents", "maxCallsPerItem"})
    void aTighterPolicyAppliesToTheHandedItem(String limit) throws Exception {
        String id = delivered(61);
        noCheckpoint(id);
        cap(id, limit);
        refusedLimit(id, limit);
    }

    // A positive plan run count never caps repairs. Zero disables builds altogether.
    private void cap(String id, String limit) {
        var item = store.load(id);
        var used = item.progress();
        var limits = item.policy().limits();
        var reduced = new WorkPolicyLimits(limits.gateTtlSeconds(),
                "maxRunsPerItem".equals(limit) ? 0 : limits.maxRunsPerItem(), limits.maxStepsPerPlan(),
                "maxWallClockSeconds".equals(limit) ? used.wallSeconds() : limits.maxWallClockSeconds(),
                "maxCostMillicents".equals(limit) ? used.costMillicents() : limits.maxCostMillicents(),
                "maxCallsPerItem".equals(limit) ? used.calls() : limits.maxCallsPerItem(), limits.protectedPaths());
        new LimitRaiseCalls.MappedLabel(policies, repository, "TEST-autonomous-land").limitedTo(reduced);
        observedAgain(id);
        assertEquals("POLICY_OBSERVED", store.load(id).milestone());
    }

    @Test void spendingThePlanRunsStillAllowsARepair() throws Exception {
        String id = delivered(61, "autonomous-one-run");
        noCheckpoint(id);
        var item = store.load(id);
        assertEquals(item.policy().limits().maxRunsPerItem(), item.progress().runs());
        resumeReview(id).statusCode(200);
        observer.advance(id);
        assertNamesTheTest(dispatchedFix());
        assertEquals(1, store.load(id).progress().runs());
        assertEquals(2, store.load(id).progress().repairs());
    }

    @Test void aCompletedReviewCanReachLandWithoutAnotherRepair() throws Exception {
        String id = lastRepair();
        reviewedAt(id, HEAD);
        var before = snapshot(id);
        resumeReview(id).statusCode(200);
        var started = snapshot(id);
        assertEquals(before.revision() + 1, started.revision());
        assertEquals(before.attempts() + 1, started.attempts());
        assertEquals("review", store.load(id).phase());
        assertEquals("active", store.load(id).workflowStatus());
        observer.advance(id);
        dispatcher.drain();
        var item = store.load(id);
        assertEquals("land", item.phase());
        assertEquals("waiting_approval", item.workflowStatus());
        assertEquals(WorkProgress.REPAIRS_PER_ITEM, item.progress().repairs());
        var after = snapshot(id);
        assertEquals(before.effects(), after.effects());
        assertEquals(before.dispatches(), after.dispatches());
        assertEquals(before.publications(), after.publications());
        assertEquals(before.rounds(), after.rounds());
    }

    private void refusedLimit(String id, String limit) throws Exception {
        refused(id, "review_fix_item_limit_reached", limit);
    }

    private void refused(String id, String reason, String detail) throws Exception {
        var before = snapshot(id);
        assertEquals(1, before.rounds().size());
        assertFalse(before.rounds().getFirst().superseded());
        assertEquals("handed", before.rounds().getFirst().state());
        assertEquals("review_fix_checks_left", before.rounds().getFirst().reason());
        var response = resumeReview(id).statusCode(409).body("reason", is(reason));
        if (detail != null) response.body("detail", is(detail));
        assertEquals(before, snapshot(id));
        observer.advance(id);
        dispatcher.drain();
        assertEquals(before, snapshot(id));
    }

    private record Snapshot(int revision, long attempts, long effects, int dispatches, int publications,
                            List<WorkReviewFixResource.Round> rounds) {}

    private Snapshot snapshot(String id) throws Exception {
        return new Snapshot(store.history(id).size(),
                count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=?", id),
                count("SELECT count(*) FROM work_run_effect WHERE work_item_id=?", id),
                heldCommands.size(), publications.size(), fixResource.get(id).rounds());
    }
}
