package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.*;
import dev.codespire.worksource.*;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static io.restassured.RestAssured.given;
import static org.junit.jupiter.api.Assertions.*;

@QuarkusTest
@io.quarkus.test.security.TestSecurity(user="TEST-operator",roles="spire-admin")
class WorkTicketClosureWebhookTest extends WorkTicketClosureFixture {
    @Test void signedCloseNeedsNoDiscoveryOrLabelAuditAndRedeliveryIsHarmless() throws Exception {
        var prior = plan("waiting_approval", "approval_required");
        var history = store.history(itemId);
        var closed = ticket().put("state", "closed").put("title", "TEST-closed-title")
                .put("updated_at", "2026-09-14T12:00:00Z");
        closed.putArray("labels");
        var delivery = signed("900123", closed, "closed");
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(closed.toString())));
        forge.resetRequests();
        assertEquals(itemId, intake.accept(delivery));
        assertEquals("ticket_closed_externally", store.load(itemId).reason());
        assertEquals("SUPERSEDED", selections.gateFromHistory(itemId, prior.gate().id()).state());
        intake.accept(delivery);
        assertEquals(history.size() + 1, store.history(itemId).size());
        assertEquals(prior.policy(), store.load(itemId).policy());
        try (var c = dataSource.getConnection()) {
            assertEquals("TEST-closed-title", titles.read(c, java.util.List.of(itemId)).get(itemId));
        }
        assertEquals(0, count("SELECT count(*) FROM work_tracker_outbox WHERE work_item_id=?", itemId));
        assertEquals(2, forge.findAll(getRequestedFor(urlEqualTo(path))).size());
        assertTrue(forge.findAll(getRequestedFor(urlPathEqualTo(path + "/timeline"))).isEmpty());
        assertTrue(forge.findAll(getRequestedFor(urlPathEqualTo("/repos/" + scope + "/issues"))).isEmpty());

        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(ticket().toString())));
        intake.accept(signed("900123", "reopened"));
        assertEquals(history.size() + 1, store.history(itemId).size());
    }

    @Test void aNewDecisionDuringTheTicketReadInvalidatesTheNotification() throws Exception {
        var prior = plan("waiting_approval", "approval_required");
        var closed = ticket().put("state", "closed");
        var delivery = signed("900123", closed, "closed");
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(closed.toString())));
        var concurrent = new WorkItemIntake();
        concurrent.policies = policies;
        concurrent.store = store;
        concurrent.closure = closure;
        concurrent.sources = new WorkSourceRegistry() {
            @Override public java.util.Optional<Source> get(UUID id) { return sources.get(id); }
            @Override public WorkSource client(Source source) {
                // Opening a client already does remote I/O. The revision must be bound before this.
                append(WorkItemLifecycle.state(prior, "stopped", "gate_expired", "WORK_ITEM_REFUSED",
                        prior.gate().resolve("EXPIRED", null, null, null), prior.progress()));
                return sources.client(source);
            }
        };
        assertEquals(itemId, concurrent.accept(delivery));
        assertEquals("gate_expired", store.load(itemId).reason());
    }

    @Test void delayedCloseAfterReopeningUsesTheOpenTicket() throws Exception {
        var prior = plan("waiting_approval", "approval_required");
        forge.resetRequests();
        intake.accept(signed("900123", ticket().put("state", "closed"), "closed"));
        assertEquals(prior, store.load(itemId));
        assertEquals(2, forge.findAll(getRequestedFor(urlEqualTo(path))).size());
        assertEquals(1, forge.findAll(getRequestedFor(urlPathEqualTo(path + "/timeline"))).size());
    }

    @Test void failedReadsLeaveTheGateOpenForASuccessfulRedelivery() throws Exception {
        var prior = plan("waiting_approval", "approval_required");
        var closed = ticket().put("state", "closed");
        var delivery = signed("900123", closed, "closed");
        for (var response : java.util.List.of(aResponse().withStatus(403), aResponse().withStatus(504),
                aResponse().withStatus(429).withHeader("Retry-After", "120"), okJson("{"),
                okJson(ticket().put("state", "unknown").toString()),
                okJson(ticket().put("id", 50002).put("state", "closed").toString()))) {
            forge.stubFor(get(urlEqualTo(path)).willReturn(response));
            assertNull(intake.accept(delivery));
            assertEquals(prior, store.load(itemId));
            assertEquals("OPEN", selections.gateFromHistory(itemId, prior.gate().id()).state());
        }
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(closed.toString())));
        intake.accept(delivery);
        assertEquals("ticket_closed_externally", store.load(itemId).reason());
        assertEquals("healthy", sources.get(source).orElseThrow().health());
    }

    @Test void closedLabelledTicketCannotCreateWorkOrChangePreparation() throws Exception {
        var closed = ticket().put("state", "closed");
        var stub = forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(closed.toString())));
        assertNull(intake.accept(signed("900123")));
        assertTrue(store.history(itemId).isEmpty());
        forge.removeStub(stub);
        intake.accept(signed("900123"));
        var preparing = store.history(itemId);
        assertFalse(preparing.isEmpty());
        closed.putArray("labels");
        forge.stubFor(get(urlEqualTo(path)).willReturn(okJson(closed.toString())));
        intake.accept(signed("900123", closed, "closed"));
        assertEquals(preparing, store.history(itemId));
    }
}
