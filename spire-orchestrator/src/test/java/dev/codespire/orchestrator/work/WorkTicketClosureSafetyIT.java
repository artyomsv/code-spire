package dev.codespire.orchestrator.work;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user="TEST-land-admin", roles="spire-admin")
class WorkTicketClosureSafetyIT extends WorkLandFixture {
    private void closedProposal(boolean merged) {
        forge.stubFor(get(urlPathEqualTo(pulls())).willReturn(okJson("""
                {"number":901,"html_url":"https://forge.example.test/TEST-pull/901","state":"closed","merged":%s}
                """.formatted(merged))));
    }

    @ParameterizedTest
    @ValueSource(booleans={true, false})
    void activeReviewAndManualFixEachBlockCompletion(boolean merged) throws Exception {
        String id = atLandGate();
        closedProposal(merged);
        execute("UPDATE review_status SET status='reviewing' WHERE review_id=?", review);
        assertBlocked(id);
        execute("UPDATE review_status SET status='completed' WHERE review_id=?", review);
        String run = "TEST-" + java.util.UUID.randomUUID();
        executeWith("""
                INSERT INTO factory_run(run_id,provider_type,workspace,slug,subject,attempt,status,harness,model,
                    base_branch,base_commit,branch,kind,review_id,finding_ref,comment_id)
                VALUES (?,'github','TEST','TEST','TEST',1,'queued','codex','TEST','main','TESTSHA0',
                    'spire/TEST','FIX',?,'TEST-finding','TEST-comment')
                """, run, review);
        try {
            assertBlocked(id);
        } finally {
            execute("DELETE FROM factory_run WHERE run_id=?", run);
        }
        assertTrue(externalClose(id));
    }

    private void assertBlocked(String id) throws Exception {
        var before = store.load(id);
        var history = store.history(id);
        int reads = pullReads();
        assertFalse(externalClose(id));
        assertEquals(reads + 1, pullReads());
        assertEquals(history, store.history(id));
        assertEquals(before, store.load(id));
        assertEquals(1, count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=? AND generation=?",
                id, before.generation()));
        if (before.gate() != null && "OPEN".equals(before.gate().state())) {
            assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE id=? AND state='OPEN' AND version=?",
                    before.gate().id(), before.gate().version()));
            assertEquals(1, count("SELECT count(*) FROM work_item WHERE id=? AND slot_reserved", id));
        }
    }

    @Test void mergedPullCannotBypassUnsettledDispatchPublicationOrRepair() throws Exception {
        String id = atLandGate();
        var waiting = store.load(id);
        closedProposal(true);
        execute("UPDATE work_run_effect SET state='uncertain' WHERE work_item_id=?", id);
        assertBlocked(id);
        execute("UPDATE work_run_effect SET state='sent' WHERE work_item_id=?", id);
        for (String state : List.of("publishing", "proposing")) {
            executeWith("UPDATE work_delivery_effect SET state=? WHERE work_item_id=?", state, id);
            assertBlocked(id);
        }
        execute("UPDATE work_delivery_effect SET state='delivered' WHERE work_item_id=?", id);
        executeWith("""
                INSERT INTO work_review_fix(fix_id,work_item_id,generation,pr_number,review_id,reviewed_head,
                                            state,target_count,targets)
                VALUES (?,?,?,901,?,?,'fixing',1,?)
                """, java.util.UUID.randomUUID(), id, waiting.generation(), review, HEAD, new byte[]{1});
        assertBlocked(id);
        execute("UPDATE work_review_fix SET state='ended' WHERE work_item_id=?", id);
        assertTrue(externalClose(id));
        assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE id=? AND state='SUPERSEDED'", waiting.gate().id()));
        assertEquals(1, count("SELECT count(*) FROM work_item WHERE id=? AND NOT slot_reserved", id));
        assertEquals(0, count("SELECT count(*) FROM work_closure_recheck WHERE work_item_id=?", id));
    }

    @ParameterizedTest
    @ValueSource(booleans={true, false})
    void mergeObservationBlocksEvenAnApparentlyClosedPullRequest(boolean merged) throws Exception {
        String id = atLandGate();
        var waiting = store.load(id);
        closedProposal(merged);
        executeWith("INSERT INTO work_land_observation(work_item_id,generation,pr_number,delivery_id,reason)"
                + " VALUES (?,?,901,'TEST-merge','reading')", id, waiting.generation());
        assertBlocked(id);
        assertEquals(waiting, store.load(id));
        execute("DELETE FROM work_land_observation WHERE work_item_id=?", id);
        assertTrue(externalClose(id));
    }

    @ParameterizedTest
    @ValueSource(booleans={true, false})
    void aRestartStillReconcilingItsCloseOwnsTheDecision(boolean merged) throws Exception {
        String id = atLandGate();
        var waiting = store.load(id);
        closedProposal(merged);
        executeWith("""
                INSERT INTO work_restart_close(work_item_id,generation,revision,repository_id,review_id,pr_number,
                    target_digest,source_branch,target_branch,head,choice,binding,requested_by,note,state)
                VALUES (?,?,?,?,?,901,'TEST-digest','TEST-work','main',?,'START_OVER','TEST-binding','TEST-admin','x','uncertain')
                """, id, waiting.generation(), store.history(id).size(), repository, review, HEAD);
        assertBlocked(id);
        assertEquals(waiting, store.load(id));
        execute("UPDATE work_restart_close SET state='applied' WHERE work_item_id=?", id);
        assertTrue(externalClose(id));
    }

    @ParameterizedTest
    @ValueSource(booleans={true, false})
    void uncertainMergeAfterStopKeepsOwnership(boolean merged) throws Exception {
        String id = approved();
        openAt(HEAD, "clean", null);
        merge(aResponse().withStatus(502));
        land.drain();
        assertEquals(200, control.stopLand(new WorkItemControl.LandRequest(id, store.history(id).size(),
                "TEST-land-admin", "TEST-stop")).status());
        assertEquals("uncertain", effect(id, "state"));
        closedProposal(merged);
        assertBlocked(id);
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals("uncertain", effect(id, "state"));
        assertEquals(0, landings(id));
        assertEquals(0, count("SELECT count(*) FROM work_tracker_outbox WHERE work_item_id=? AND effect_class='post_land'", id));
    }
}
