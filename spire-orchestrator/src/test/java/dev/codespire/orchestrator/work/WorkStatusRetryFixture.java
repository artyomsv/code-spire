package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

import dev.codespire.contract.work.WorkGate;
import java.util.List;

abstract class WorkStatusRetryFixture extends WorkAutomaticRetryFixture {
    String waiting() throws Exception {
        String id = delivered(61);
        reviewedAt(id, HEAD);
        observer.advance(id);
        asksForLand(id);
        assertEquals(List.of("status"), resource.get(id).automaticRetry().waitsFor());
        return id;
    }

    enum Merge { CLEAN, CONFLICT }

    void failing(Merge merge) {
        gateReads(HEAD);
        checks(HEAD, "failure");
        if (merge == Merge.CONFLICT) dirty(HEAD);
        else forge.stubFor(get(urlPathEqualTo("/repos/" + scope + "/git/ref/heads/main"))
                .willReturn(okJson("{\"object\":{\"sha\":\"" + TIP + "\"}}")));
    }

    void assertBatch(String id, Merge merge) throws Exception {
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

    void assertWithdrawn(String id, WorkGate gate) throws Exception {
        assertEquals(1, count("SELECT count(*) FROM work_item_gate WHERE id=? AND state='SUPERSEDED'", gate.id()));
        assertEquals(409, transitions.answer(gate.id(), gate.version(), "TEST-late", true, null, "TEST-admin").status());
        assertEquals(0, count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=? AND phase='land'", id));
        assertEquals(0, count("SELECT count(*) FROM work_land_effect WHERE work_item_id=?", id));
        assertEquals(0, merges());
        assertEquals(0, fileReads());
    }

    void noRepair(String id, int lands) throws Exception {
        assertEquals(0, repairMarks(id));
        assertEquals(0, store.load(id).progress().repairs());
        assertEquals(0, count("SELECT count(*) FROM work_review_fix WHERE work_item_id=?", id));
        assertEquals(lands, count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=? AND phase='land'", id));
        assertEquals(lands, count("SELECT count(*) FROM work_land_effect WHERE work_item_id=?", id));
        dispatcher.drain();
        assertEquals(1, heldCommands.size());
        assertEquals(1, runCount(id));
        assertEquals(0, merges());
    }
}
