package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.*;
import io.quarkus.test.junit.QuarkusTest;
import org.junit.jupiter.api.*;
import static org.junit.jupiter.api.Assertions.*;

/** The real aggregate, authority reads and PostgreSQL projections; the forge is TEST WireMock. */
@QuarkusTest
class WorkTrackerGateIT extends WorkGateFixture {
    @Test void stillAllowedTrackerActorCanRejectAfterAuthorityChange() throws Exception {
        WorkGate gate = planGate();
        allowAnotherActor();
        var delivery = comment(command(gate).replace("/approve", "/reject"), "900123", "TEST-reject");
        intake.accept(delivery);
        intake.accept(delivery);
        assertEquals(1, resolved());
        WorkItemEvent item = store.load(itemId);
        assertEquals("stopped", item.workflowStatus());
        assertEquals("REJECTED", item.gate().state());
        assertEquals("tracker", item.gate().channel());
        assertEquals("900123", item.gate().resolver());
    }
}
