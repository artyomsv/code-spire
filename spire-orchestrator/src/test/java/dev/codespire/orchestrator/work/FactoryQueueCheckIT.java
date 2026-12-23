package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.tomakehurst.wiremock.client.WireMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A check waits for a slot, its time limit counts from the send, and its slot always comes back. */
@QuarkusTest
@TestSecurity(user = "TEST-queue-admin", roles = "spire-admin")
class FactoryQueueCheckIT extends FactoryQueueFixture {

    @Inject WorkVerifyDeadline deadline;

    @Test
    void aCheckWaitsForASlotAndItsLimitCountsFromTheSend() throws Exception {
        workerWithSlots(1);
        buildsWait(1);
        queue.pass();
        checkpoint(heldCommands.getFirst());
        UUID check = attempt(items.getFirst());
        workerWithSlots(0);
        queue.pass();
        assertEquals("pending", effect("work_verify_effect", check));
        assertTrue(verifies.isEmpty());
        // The check may take 60 s, and the deadline adds 15 minutes.
        executeWith("UPDATE work_verify_effect SET created_at=now()-interval '1 hour' WHERE attempt_id=?", check);
        assertEquals(0, deadline.expire(Instant.now()), "a waiting check never expires");

        workerWithSlots(1);
        queue.pass();
        assertEquals("sent", effect("work_verify_effect", check));
        assertEquals(1, slotsInUse());
        assertEquals(0, deadline.expire(Instant.now()));

        // A row that was sent before the clock had its own column.
        executeWith("UPDATE work_verify_effect SET sent_at=NULL WHERE attempt_id=?", check);
        assertEquals(1, deadline.expire(Instant.now()));
        assertEquals(0, slotsInUse());
    }

    /** The item was readmitted and builds again: no build is there to name, but the old check still held a slot. */
    @Test
    void aSilentCheckOfAnOlderGenerationGivesItsSlotBack() throws Exception {
        buildsWait(1);
        String id = items.getFirst();
        queue.pass();
        checkpoint(heldCommands.getFirst());
        UUID check = attempt(id);
        queue.pass();
        assertEquals("sent", effect("work_verify_effect", check));
        ticketLabel("");
        var observed = transitions.observe(store.load(id));
        store.reconcile(observed.source(), observed.policy().revision(), observed.evidence(), "TEST-label-removed");
        assertEquals("not_eligible", store.load(id).workflowStatus());
        ticketLabel("TEST-autonomous");
        assertEquals(200, transitions.resume(id, store.history(id).size(), true).status());
        assertEquals("build", store.load(id).phase());
        assertNull(store.load(id).progress().execution());
        assertEquals(List.of(FactoryOrder.Kind.FIRST_BUILD), queueKinds(), "a new generation starts with a first build");

        assertEquals(1, deadline.expire(Instant.now().plus(Duration.ofHours(2))));

        assertEquals("refused", effect("work_verify_effect", check));
        assertEquals(0, slotsInUse());
    }

    private void ticketLabel(String label) {
        String endpoint = "/repos/" + scope + "/issues/81";
        var ticket = mapper.createObjectNode().put("id", 50081).put("number", 81).put("repository_url", forge.baseUrl() + "/repos/" + scope)
                .put("html_url", forge.baseUrl() + "/" + scope + "/issues/81").put("title", "TEST-prepared-task")
                .put("body", "TEST-identical task").put("state", "open");
        var labels = ticket.putArray("labels");
        if (!label.isEmpty()) {
            labels.add(label);
        }
        forge.stubFor(WireMock.get(WireMock.urlEqualTo(endpoint))
                .willReturn(WireMock.okJson(ticket.toString())));
    }
}
