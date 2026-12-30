package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkPolicyLimits;
import dev.codespire.contract.work.WorkProgress;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

@QuarkusTest
@TestSecurity(user = "TEST-review-fix-admin", roles = "spire-admin")
class WorkAutomaticRetryStatusIT extends WorkAutomaticRetryFixture {
    private String waiting() throws Exception {
        String id = delivered(61);
        reviewedAt(id, HEAD);
        observer.advance(id);
        asksForLand(id);
        assertEquals(List.of("status"), resource.get(id).automaticRetry().waitsFor());
        return id;
    }

    enum Merge { CLEAN, CONFLICT }

    private void failing(Merge merge) {
        gateReads(HEAD);
        checks(HEAD, "failure");
        if (merge == Merge.CONFLICT) dirty(HEAD);
        else forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/git/ref/heads/main"))
                .willReturn(okJson("{\"object\":{\"sha\":\"" + TIP + "\"}}")));
    }

    @ParameterizedTest @EnumSource(Merge.class)
    void watchWithdrawsTheGateAndStartsOnePinnedBatch(Merge merge) throws Exception {
        String id = waiting();
        WorkGate gate = store.load(id).gate();
        failing(merge);
        watch.check();
        watch.check();
        assertEquals("build", store.load(id).phase());
        assertEquals("active", store.load(id).workflowStatus());
        assertEquals(1, repairMarks(id));
        assertEquals("retry_land_status", marks(id).getFirst().reason());
        assertEquals(1, store.load(id).progress().repairs());
        assertBatch(id, merge);
        assertWithdrawn(id, gate);
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        assertEquals(HEAD, fix.execution().baseCommit());
        assertEquals(TIP, fix.mergedBaseTip());
        assertTrue(fix.execution().prompt().contains("TEST-ci said so"));
    }

    private void assertBatch(String id, Merge merge) throws Exception {
        boolean conflict = merge == Merge.CONFLICT;
        assertEquals(1, fixResource.get(id).rounds().size());
        assertEquals("checks", batchColumn(id, 1, "target_kind"));
        assertEquals(conflict ? "2" : "1", batchColumn(id, 1, "target_count"));
        assertEquals(conflict ? "t" : "f", batchColumn(id, 1, "repairs_conflict"));
        assertEquals("main", batchColumn(id, 1, "base_branch"));
        assertEquals(TIP, batchColumn(id, 1, "base_tip"));
        assertFalse(batchColumn(id, 1, "encode(targets,'escape')").contains("TEST-ci said so"));
        assertFalse(store.history(id).toString().contains("TEST-ci said so"));
    }

    private void assertWithdrawn(String id, WorkGate gate) throws Exception {
        assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE id=? AND state='SUPERSEDED'", gate.id()));
        assertEquals(409, transitions.answer(gate.id(), gate.version(), "TEST-late", true, null, "TEST-admin").status());
        assertEquals(0, count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=? AND phase='land'", id));
        assertEquals(0, count("SELECT count(*) FROM work_land_effect WHERE work_item_id=?", id));
        assertEquals(0, merges());
        assertEquals(0, fileReads());
    }

    @Test void missingPinLeavesTheGateOpenUntilTheNextGoodRead() throws Exception {
        String id = waiting();
        failing(Merge.CLEAN);
        forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/git/ref/heads/main")).willReturn(notFound()));
        theWatchStartsNothing(id);
        asksForLand(id);
        assertEquals(0, store.load(id).progress().repairs());
        failing(Merge.CLEAN);
        watch.check();
        assertEquals(1, repairMarks(id));
    }

    @Test void aFailureThatClearsDuringEvidenceCollectionLeavesTheGateOpen() throws Exception {
        String id = waiting();
        failing(Merge.CLEAN);
        QuarkusMock.installMockForType(new WorkReviewFixModel() {
            @Override boolean sameModel(WorkItemEvent item) {
                checks(HEAD, "success");
                return false;
            }
        }, WorkReviewFixModel.class);
        int reads = pullReads();
        theWatchStartsNothing(id);
        assertTrue(pullReads() >= reads + 3);
        asksForLand(id);
    }

    @Test void anotherAutomaticFixOwnsThePullRequest() throws Exception {
        String id = waiting();
        failing(Merge.CLEAN);
        try (Connection c = dataSource.getConnection()) {
            reviewFixes.insert(c, new WorkReviewFixRows.Row(UUID.randomUUID(), store.load(id), review, MOVED, "fixing", null, null,
                    List.of(WorkReviewFixPrompt.conflict(1, "main")), false, "conflict", new WorkReviewFixRows.Base("main", TIP, true)));
        }
        theWatchStartsNothing(id);
        assertTrue(resource.get(id).automaticRetry().busy());
        asksForLand(id);
    }

    @Test void aPolicyChangeCannotSpendTheOpenGatesRepair() throws Exception {
        String id = waiting();
        failing(Merge.CLEAN);
        LimitRaiseCalls.MappedLabel label = new LimitRaiseCalls.MappedLabel(policies, repository, "TEST-autonomous-land");
        WorkPolicyLimits limits = new WorkPolicyLimits(3600, 4, 20, 7200, 2_000_000, 40, Set.of("TEST-sensitive/**"));
        label.limitedTo(limits, Map.entry(WorkPolicy.Phase.REVIEW, "approve"));
        theWatchStartsNothing(id);
        assertEquals(0, store.load(id).progress().repairs());
    }

    enum Guard { APPROVED, REJECTED, EXPIRED, MANUAL_REVIEW, AUTHORITY, LIMIT, BUSY, DRAFT, EXCLUDED, CONFLICT_ONLY, BLOCKED }

    @ParameterizedTest @EnumSource(Guard.class)
    void noRepairWhenTheDecisionIsIneligible(Guard guard) throws Exception {
        String id = guard == Guard.MANUAL_REVIEW ? atLandGate("autonomous-land-review-approve") : waiting();
        WorkGate gate = store.load(id).gate();
        failing(Merge.CLEAN);
        switch (guard) {
            case APPROVED -> approve(id);
            case REJECTED -> assertEquals(200, transitions.answer(gate.id(), gate.version(), "TEST-stop", false, null, "TEST-admin").status());
            case EXPIRED -> clockAt(gate.expiresAt().plusSeconds(1));
            case MANUAL_REVIEW -> { }
            case AUTHORITY -> execute("DELETE FROM work_source_actor WHERE source_id=?", source);
            case LIMIT -> repairsUsed(id, WorkProgress.REPAIRS_PER_ITEM);
            case BUSY -> queueManualFix();
            case DRAFT -> {
                ObjectNode draft = (ObjectNode) mapper.readTree(pullJson("open", false, HEAD, "blocked", null));
                forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson(draft.put("draft", true).toString())));
            }
            case EXCLUDED -> requires("TEST-other");
            case CONFLICT_ONLY -> conflictsNow(TIP);
            case BLOCKED -> reviewedAt(id, HEAD, blocker("TEST-blocker"));
        }
        theWatchStartsNothing(id);
        assertEquals(0, repairMarks(id));
        assertEquals(0, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=?", id));
    }
}
