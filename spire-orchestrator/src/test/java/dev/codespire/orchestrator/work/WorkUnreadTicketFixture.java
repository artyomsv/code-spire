package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.stubbing.StubMapping;
import io.quarkus.test.junit.QuarkusMock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** A tracker that stops answering, and a clock that moves on (artyomsv/code-spire#825). */
abstract class WorkUnreadTicketFixture extends WorkDeliveryFixture {

    static final int TICKET = 55;
    static final int SPECIFICATION = 71;
    private Instant fixedTime;

    StubMapping unanswered(int issue, ResponseDefinitionBuilder answer) {
        return forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/" + issue)).willReturn(answer));
    }

    StubMapping outage() {
        return unanswered(TICKET, aResponse().withStatus(503));
    }

    long deliveries(UUID attempt, String condition) throws Exception {
        return count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id=? AND " + condition, attempt);
    }

    long waitingBuilds(String id) throws Exception {
        return count("SELECT count(*) FROM work_run_effect WHERE work_item_id=? AND state='pending'", id);
    }

    void later(Duration by) {
        at(Instant.now().plus(by));
    }

    void at(Instant then) {
        if (fixedTime != null) {
            fixedTime = then;
            return;
        }
        fixedTime = then;
        QuarkusMock.installMockForType(new WorkClock() {
            @Override
            public Instant now() {
                return fixedTime;
            }
        }, WorkClock.class);
    }

    void assertActive(String id) {
        assertEquals("active", store.load(id).workflowStatus(), store.load(id).reason());
    }

    /** How often the ticket was asked for since {@code forge.resetRequests()}. */
    int ticketReads() {
        return forge.findAll(getRequestedFor(urlEqualTo("/repos/" + scope + "/issues/" + TICKET))).size();
    }
}
