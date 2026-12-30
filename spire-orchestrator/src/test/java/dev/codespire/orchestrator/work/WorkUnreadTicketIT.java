package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.moreThanOrExactly;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.tomakehurst.wiremock.client.ResponseDefinitionBuilder;
import com.github.tomakehurst.wiremock.stubbing.StubMapping;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A ticket that cannot be read for a while costs an item nothing but time (artyomsv/code-spire#825). */
@QuarkusTest
@TestSecurity(user = "TEST-delivery-admin", roles = "spire-admin")
class WorkUnreadTicketIT extends WorkDeliveryFixture {

    private static final int TICKET = 55;
    private static final int SPECIFICATION = 71;

    private StubMapping unanswered(int issue, ResponseDefinitionBuilder answer) {
        return forge.stubFor(get(urlEqualTo("/repos/" + scope + "/issues/" + issue)).willReturn(answer));
    }

    private StubMapping outage() {
        return unanswered(TICKET, aResponse().withStatus(503));
    }

    private long deliveries(UUID attempt, String condition) throws Exception {
        return count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id=? AND " + condition, attempt);
    }

    private long waitingBuilds(String id) throws Exception {
        return count("SELECT count(*) FROM work_run_effect WHERE work_item_id=? AND state='pending'", id);
    }

    private void later(Duration by) {
        Instant then = Instant.now().plus(by);
        QuarkusMock.installMockForType(new WorkClock() {
            @Override
            public Instant now() {
                return then;
            }
        }, WorkClock.class);
    }

    private void assertActive(String id) {
        assertEquals("active", store.load(id).workflowStatus(), store.load(id).reason());
    }

    @Test
    void aFinishedBuildWaitsForTheTrackerAndIsThenPushed() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        StubMapping outage = outage();

        delivery.advance(attempt);

        assertActive(id);
        assertTrue(permits.isEmpty());
        assertEquals(1, deliveries(attempt, "state='pending'"));

        forge.removeStub(outage);
        delivery.advance(attempt);
        assertTrue(permits.isEmpty(), "the next read is not due yet");

        later(WorkUnreadTicket.PAUSE);
        delivery.advance(attempt);
        assertEquals(1, permits.size());
    }

    @Test
    void aPushedBuildStillGetsItsPullRequestAfterTheOutage() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        forge.stubFor(post(urlPathEqualTo(pulls())).willReturn(okJson(proposed(false))));
        delivery.advance(attempt);
        publisherFinished(id);
        StubMapping outage = outage();

        delivery.advance(attempt);

        assertActive(id);
        assertEquals(1, deliveries(attempt, "state='pushed'"));
        forge.verify(0, postRequestedFor(urlPathEqualTo(pulls())));

        forge.removeStub(outage);
        later(WorkUnreadTicket.PAUSE);
        delivery.advance(attempt);

        assertEquals("review", store.load(id).phase());
        forge.verify(1, postRequestedFor(urlPathEqualTo(pulls())));
    }

    @Test
    void anOutageTakesNoPermitBack() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        delivery.advance(attempt);
        outage();

        delivery.advance(attempt);

        assertTrue(cancelled.isEmpty());
        assertActive(id);
        assertEquals(1, deliveries(attempt, "state='publishing'"));
    }

    @Test
    void aRateLimitWaitsForItsReset() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        unanswered(TICKET, aResponse().withStatus(429).withHeader("Retry-After", "600"));

        delivery.advance(attempt);

        assertActive(id);
        forge.resetRequests();
        later(Duration.ofMinutes(9));
        delivery.advance(attempt);
        forge.verify(0, getRequestedFor(urlEqualTo("/repos/" + scope + "/issues/" + TICKET)));
        later(Duration.ofMinutes(11));
        delivery.advance(attempt);
        forge.verify(moreThanOrExactly(1), getRequestedFor(urlEqualTo("/repos/" + scope + "/issues/" + TICKET)));
    }

    @Test
    void aTrackerThatNeverAnswersEndsTheDeliveryByItsName() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        outage();
        delivery.advance(attempt);
        later(WorkUnreadTicket.LONGEST.minusMinutes(1));
        delivery.advance(attempt);
        assertActive(id);

        later(WorkUnreadTicket.LONGEST.plusMinutes(1));
        delivery.advance(attempt);

        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals("tracker_unavailable", store.load(id).reason());
    }

    @Test
    void aSourceThatIsSwitchedOffIsNotWaitedFor() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        outage();
        execute("UPDATE work_source SET enabled=false WHERE id=?", source);

        delivery.advance(attempt);

        assertEquals(1, deliveries(attempt, "state='refused'"));
    }

    @Test
    void aBuildWaitsForTheTrackerAndIsThenSent() throws Exception {
        String id = admit("autonomous", TICKET);
        register(id);
        StubMapping outage = outage();

        dispatcher.drain();

        assertEquals(0, runCount(id));
        assertActive(id);
        assertEquals(1, waitingBuilds(id));

        forge.removeStub(outage);
        dispatcher.drain();
        assertEquals(0, runCount(id), "it is not due yet");

        later(WorkUnreadTicket.PAUSE);
        dispatcher.drain();
        assertEquals(1, runCount(id));
    }

    @Test
    void aSpecificationThatCannotBeReadIsWaitedForToo() throws Exception {
        String id = admit("autonomous", TICKET);
        register(id);
        unanswered(SPECIFICATION, aResponse().withStatus(503));

        dispatcher.drain();

        assertActive(id);
        assertEquals(1, waitingBuilds(id));
    }
}
