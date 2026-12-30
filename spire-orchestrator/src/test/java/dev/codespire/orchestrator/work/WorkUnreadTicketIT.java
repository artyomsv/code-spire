package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.tomakehurst.wiremock.stubbing.StubMapping;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** A ticket that cannot be read for a while costs an item nothing but time (artyomsv/code-spire#825). */
@QuarkusTest
@TestSecurity(user = "TEST-delivery-admin", roles = "spire-admin")
class WorkUnreadTicketIT extends WorkUnreadTicketFixture {

    @Inject
    WorkUnreadTicket unread;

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
        assertEquals(0, ticketReads());
        later(Duration.ofMinutes(11));
        delivery.advance(attempt);
        assertTrue(ticketReads() > 0);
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
        Instant start = Instant.now();
        at(start);
        forge.resetRequests();
        outage();

        delivery.advance(attempt);

        int reads = ticketReads();
        assertTrue(reads > 0);
        assertTrue(unread.mustWait(attempt, "tracker_unavailable"));
        assertActive(id);
        assertEquals(1, deliveries(attempt, "state='pending'"));
        assertTrue(permits.isEmpty());

        execute("UPDATE work_source SET enabled=false WHERE id=?", source);
        at(start.plus(WorkUnreadTicket.PAUSE.dividedBy(2)));
        delivery.advance(attempt);

        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals("source_unavailable", store.load(id).reason());
        assertEquals(1, deliveries(attempt, "state='refused' AND reason='source_unavailable'"));
        assertEquals(reads, ticketReads());
        assertTrue(permits.isEmpty());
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

    /** One wait ends before the push and another one begins after it: the second has its own two hours. */
    @Test
    void aSecondOutageOfOneDeliveryHasItsOwnTime() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        StubMapping outage = outage();
        delivery.advance(attempt);
        forge.removeStub(outage);
        later(WorkUnreadTicket.LONGEST.minusMinutes(1));
        delivery.advance(attempt);
        assertEquals(1, permits.size());
        publisherFinished(id);
        outage();

        later(WorkUnreadTicket.LONGEST.plusMinutes(1));
        delivery.advance(attempt);

        assertActive(id);
        assertEquals(1, deliveries(attempt, "state='pushed'"));
    }

    /** The reset comes after the two hours: the work ends at the two hours, and the tracker is not asked before its reset. */
    @Test
    void aLateResetDoesNotMakeTheWaitLonger() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        outage();
        delivery.advance(attempt);
        unanswered(TICKET, aResponse().withStatus(429).withHeader("Retry-After", "10800"));
        later(WorkUnreadTicket.LONGEST.minusMinutes(1));
        delivery.advance(attempt);
        assertActive(id);
        forge.resetRequests();

        later(WorkUnreadTicket.LONGEST.plusMinutes(1));
        delivery.advance(attempt);

        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals("tracker_rate_limited", store.load(id).reason());
        assertEquals(0, ticketReads());
    }

    /** A claim that could not finish at the end of the wait gives no new two hours. */
    @Test
    void theEndOfTheWaitStaysTheEnd() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        outage();
        unread.observe(attempt, store.load(id));
        assertTrue(unread.mustWait(attempt, "tracker_unavailable"));

        later(WorkUnreadTicket.LONGEST.plusMinutes(1));
        unread.observe(attempt, store.load(id));
        assertFalse(unread.mustWait(attempt, "tracker_unavailable"));
        unread.observe(attempt, store.load(id));
        assertFalse(unread.mustWait(attempt, "tracker_unavailable"));
    }
}
