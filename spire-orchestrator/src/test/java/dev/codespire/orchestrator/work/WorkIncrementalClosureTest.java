package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.stubbing.StubMapping;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.WorkSourceDelivery;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import java.util.List;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class WorkIncrementalClosureTest extends WorkTicketClosureFixture {
    @Test void incrementalChangesReachAnUnlabelledPlanWithoutAWebhook() throws Exception {
        lists(ticket());
        assertTrue(scanner.scan(source));
        WorkItemEvent prior = admittedPlan("awaiting_input", "plan_invalid");
        ObjectNode closed = ticket().put("state", "closed");
        closed.putArray("labels");
        listsChanged(closed);
        forge.resetRequests();
        assertTrue(scanner.scan(source)); // The ticket has already reopened.
        assertEquals(prior, store.load(itemId));
        assertEquals(2, reads(path));

        StubMapping stub = forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(closed.toString())));
        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertEquals(1, reads(path));
        assertEquals("ticket_closed_externally", store.load(itemId).reason());
        List<EventEnvelope> completed = store.history(itemId);
        assertTrue(scanner.scan(source));
        forge.removeStub(stub);
        listsChanged(ticket());
        assertTrue(scanner.scan(source));
        assertEquals(completed, store.history(itemId));
    }

    @Test void signedDeliveryAndIncrementalScanReadTheSameRevision() throws Exception {
        lists();
        assertTrue(scanner.scan(source));
        WorkItemEvent prior = plan("waiting_approval", "approval_required");
        int revision = store.history(itemId).size();
        ObjectNode closed = ticket().put("state", "closed");
        WorkSourceDelivery delivery = signed("900123", closed, "closed");
        listsChanged(closed);
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(closed.toString())));
        forge.resetRequests();
        CyclicBarrier bothReading = new CyclicBarrier(2);
        forge.addMockServiceRequestListener((request, response) -> {
            if (!path.equals(request.getUrl())) return;
            try { bothReading.await(10, TimeUnit.SECONDS); }
            catch (Exception failure) { throw new IllegalStateException(failure); }
        });
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            Future<Boolean> scan = pool.submit(() -> scanner.scan(source));
            Future<String> hook = pool.submit(() -> intake.accept(delivery));
            assertTrue(scan.get());
            assertEquals(itemId, hook.get());
        }
        assertFalse(bothReading.isBroken());
        assertEquals(2, reads(path));
        assertEquals(revision + 1, store.history(itemId).size());
        assertEquals("ticket_closed_externally", store.load(itemId).reason());
        assertEquals("SUPERSEDED", selections.gateFromHistory(itemId, prior.gate().id()).state());
        assertEquals(0, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
        assertEquals(0, count("SELECT count(*) FROM work_tracker_outbox WHERE work_item_id=?", itemId));
    }
}
