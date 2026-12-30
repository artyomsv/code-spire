package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A "no" that is known is not put off by an answer that is missing (artyomsv/code-spire#825). */
@QuarkusTest
@TestSecurity(user = "TEST-delivery-admin", roles = "spire-admin")
class WorkUnreadTicketAuthorityIT extends WorkUnreadTicketFixture {

    private static final int PLAN = 72;
    private static final int PLAN_ID = 57002;

    private void specificationUnread() {
        unanswered(SPECIFICATION, aResponse().withStatus(503));
    }

    private void labelsRemoved(String id) {
        ObjectNode ticket = mapper.createObjectNode().put("id", 50000 + TICKET).put("number", TICKET)
                .put("repository_url", forge.baseUrl() + "/repos/" + scope).put("html_url", store.load(id).issue().link().toString())
                .put("title", "TEST-prepared-task").put("body", "TEST-identical task").put("state", "open");
        ticket.putArray("labels");
        unanswered(TICKET, okJson(ticket.toString()));
    }

    private void assertStopped(String id, String reason) {
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals(reason, store.load(id).reason());
    }

    @Test
    void aChangedPolicyTakesAPermitBackDuringAnOutage() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        delivery.advance(attempt);
        outage();
        delivery.advance(attempt);
        assertTrue(cancelled.isEmpty());
        disableDelivery();

        delivery.advance(attempt);

        assertEquals(List.of(permits.getFirst().runId()), cancelled);
        assertStopped(id, "policy_changed_before_delivery");
    }

    @Test
    void aPermitThatIsOutAsksALimitedTrackerNoMore() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        delivery.advance(attempt);
        unanswered(TICKET, aResponse().withStatus(429).withHeader("Retry-After", "600"));
        delivery.advance(attempt);
        forge.resetRequests();

        delivery.advance(attempt);

        assertEquals(0, ticketReads());
        assertEquals(1, deliveries(attempt, "state='publishing'"));
    }

    @Test
    void aRemovedLabelRefusesADeliveryWhoseSpecificationIsUnread() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        specificationUnread();
        labelsRemoved(id);

        delivery.advance(attempt);

        assertStopped(id, "policy_changed_before_delivery");
    }

    @Test
    void aRemovedLabelRefusesABuildWhoseSpecificationIsUnread() throws Exception {
        String id = admit("autonomous", TICKET);
        register(id);
        specificationUnread();
        labelsRemoved(id);

        dispatcher.drain();

        assertEquals(0, runCount(id));
        assertStopped(id, "policy_changed_before_dispatch");
    }

    @Test
    void anEmptyPlanIsAnAnswer() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        stubArtifact(PLAN, PLAN_ID, " ");

        delivery.advance(attempt);

        assertStopped(id, "artifacts_unavailable");
    }

    @Test
    void anOldDeliveryIsRefusedDuringAnOutage() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        control.suspend(id, "tracker", "TEST-stale-delivery", "900123", null);
        execute("UPDATE work_delivery_effect SET state='pending', reason=NULL WHERE attempt_id=?", attempt);
        outage();

        delivery.advance(attempt);

        assertEquals(1, deliveries(attempt, "state='refused' AND reason='work_item_changed'"));
    }

    @Test
    void anOldBuildIsRefusedDuringAnOutage() throws Exception {
        String id = admit("autonomous", TICKET);
        register(id);
        control.suspend(id, "tracker", "TEST-stale-build", "900123", null);
        execute("UPDATE work_run_effect SET state='pending', reason=NULL WHERE work_item_id=?", id);
        outage();

        dispatcher.drain();

        assertEquals(0, waitingBuilds(id));
        assertEquals(0, runCount(id));
    }
}
