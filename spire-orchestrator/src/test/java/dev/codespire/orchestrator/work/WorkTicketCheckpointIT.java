package dev.codespire.orchestrator.work;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@TestSecurity(user="TEST-admin", roles="spire-admin")
class WorkTicketCheckpointIT extends WorkVerifyGateFixture {
    @Test void onlyProcessedCheckpointsCanBeRetiredAtClosure() throws Exception {
        var item = openFailed();
        String id = item.workItemId();
        execute("UPDATE work_run_effect SET ready_processed=false WHERE work_item_id=?", id);
        assertFalse(externalClose(id));
        execute("UPDATE work_run_effect SET ready_processed=true WHERE work_item_id=?", id);
        execute("UPDATE work_run_effect SET result_payload=ready_payload WHERE work_item_id=?", id);
        assertFalse(externalClose(id), "a terminal report is still being applied");
        execute("UPDATE work_run_effect SET result_payload=NULL WHERE work_item_id=?", id);
        assertEquals(0, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id));
        assertTrue(externalClose(id));
        assertEquals(1, count("SELECT count(*) FROM work_run_hold_outbox WHERE work_item_id=?", id));
        assertEquals("SUPERSEDED", transitions.gateFromHistory(id, item.gate().id()).state());
    }

    @Test void reusedPreparationNeedsRoomForAnotherBuild() throws Exception {
        String id = openFailed().workItemId();
        assertTrue(externalClose(id));
        var closed = store.load(id);
        assertNotNull(closed.readmit().preparation());
        var pin = new WorkPolicyRegistry.Pin(profiles.get("autonomous-one-run").id(), 1);
        policies.save(repository, new WorkPolicyRegistry.Input(policies.get(repository).revision(),
                pin, Map.of("TEST-autonomous", pin)));
        assertEquals("policy_cap_reached", transitions.resume(id, store.history(id).size(), true).reason());
        assertEquals(closed, store.load(id));
    }
}
