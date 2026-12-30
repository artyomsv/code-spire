package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.github.tomakehurst.wiremock.stubbing.StubMapping;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.WorkSourceDelivery;
import dev.codespire.contract.work.WorkItemEvent;
import io.quarkus.test.junit.QuarkusTest;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.Test;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
class WorkIncrementalClosureTest extends WorkTicketClosureFixture {
    private long pending() throws Exception {
        return count("SELECT count(*) FROM work_closure_recheck WHERE source_id=? AND work_item_id=?", source, itemId);
    }

    private void blockedDuringPreparation() throws Exception {
        lists(ticket());
        assertTrue(scanner.scan(source));
        var closed = ticket().put("state", "closed");
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(closed.toString())));
        var delivery = signed("900123", closed, "closed");
        var original = store.history(itemId);
        intake.accept(delivery);
        intake.accept(delivery);
        assertEquals(original, store.history(itemId));
        assertEquals(1, pending());
        listsChanged();
        forge.resetRequests();
    }

    @Test void emptyIncrementalListRetriesOnlyTheBlockedTicketAfterPreparation() throws Exception {
        blockedDuringPreparation();
        var waiting = admittedPlan("waiting_approval", "approval_required");
        var failure = forge.stubFor(get(urlEqualTo(path)).willReturn(aResponse().withStatus(503)));
        for (int i = 0; i < 3; i++) assertFalse(scanner.scan(source));
        assertEquals(3, reads(path));
        assertEquals(waiting, store.load(itemId));
        assertEquals(1, pending());
        forge.removeStub(failure);

        assertTrue(scanner.scan(source));
        assertEquals(4, reads(path));
        assertEquals(0, reads(path + "/timeline?per_page=100&page=1"));
        assertEquals("ticket_closed_externally", store.load(itemId).reason());
        assertEquals("SUPERSEDED", selections.gateFromHistory(itemId, waiting.gate().id()).state());
        assertEquals(0, pending());
    }

    @Test void reopenedBeforeRecheckKeepsTheGateAndDropsTheRequest() throws Exception {
        blockedDuringPreparation();
        var waiting = admittedPlan("waiting_approval", "approval_required");
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().toString())));
        assertTrue(scanner.scan(source));
        assertEquals(1, reads(path));
        assertEquals(waiting, store.load(itemId));
        assertEquals(0, pending());
    }

    @Test void aPausedRequestCannotFollowTheItemIntoAnotherGeneration() throws Exception {
        blockedDuringPreparation();
        var prior = admittedPlan("stopped", "gate_expired");
        var failure = forge.stubFor(get(urlEqualTo(path)).willReturn(aResponse().withStatus(503)));
        assertFalse(scanner.scan(source));
        assertEquals(1, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=? AND recheck_token IS NOT NULL", source));
        append(prior.readmit());
        assertEquals(0, pending());
        var next = store.history(itemId);
        forge.removeStub(failure);
        assertTrue(scanner.scan(source));
        assertEquals(next, store.history(itemId));
        assertEquals(0, count("SELECT count(*) FROM work_scan_candidate WHERE source_id=?", source));
    }

    @Test void queuedBuildSharesListedAndFullReadsThenFinishesOnAnEmptyDelta() throws Exception {
        var waiting = plan("waiting_approval", "approval_required");
        UUID attempt = UUID.randomUUID();
        executeWith("INSERT INTO work_phase_attempt(id,work_item_id,generation,phase,state,started_at)"
                + " VALUES (?,?,?,'build','started',now())", attempt, itemId, waiting.generation());
        executeWith("INSERT INTO work_run_effect(attempt_id,work_item_id,generation,state) VALUES (?,?,?,'pending')",
                attempt, itemId, waiting.generation());
        var closed = ticket().put("state", "closed");
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(closed.toString())));
        intake.accept(signed("900123", closed, "closed"));
        lists();
        forge.resetRequests();
        assertTrue(scanner.scan(source));
        assertEquals(1, reads(path));
        assertEquals(1, pending());

        execute("UPDATE work_run_effect SET state='uncertain' WHERE attempt_id=?", attempt);
        listsChanged(closed, closed);
        assertTrue(scanner.scan(source));
        assertEquals(2, reads(path));
        assertEquals(waiting, store.load(itemId));
        assertEquals(1, pending());

        execute("UPDATE work_run_effect SET state='refused' WHERE attempt_id=?", attempt);
        listsChanged();
        assertTrue(scanner.scan(source));
        assertEquals(3, reads(path));
        assertEquals("ticket_closed_externally", store.load(itemId).reason());
        assertEquals(0, pending());
    }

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
            catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(failure);
            } catch (BrokenBarrierException | TimeoutException failure) {
                throw new IllegalStateException(failure);
            }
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
