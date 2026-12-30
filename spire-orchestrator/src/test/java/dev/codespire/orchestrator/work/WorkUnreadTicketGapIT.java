package dev.codespire.orchestrator.work;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

@QuarkusTest
@TestSecurity(user = "TEST-delivery-admin", roles = "spire-admin")
class WorkUnreadTicketGapIT extends WorkUnreadTicketFixture {

    @Inject
    WorkUnreadTicket unread;

    @Test
    void minuteRetriesAndALateRateLimitKeepTheOriginalDeadline() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        Instant start = Instant.now();
        Instant deadline = start.plus(2, ChronoUnit.HOURS);
        outage();
        for (int minute = 0; minute < 119; minute++) {
            at(start.plus(minute, ChronoUnit.MINUTES));
            advanceWithTicketRead(attempt);
            assertActive(id);
        }

        unanswered(TICKET, aResponse().withStatus(429).withHeader("Retry-After", "10800"));
        at(deadline.minus(1, ChronoUnit.MINUTES));
        advanceWithTicketRead(attempt);
        forge.resetRequests();
        at(deadline.minusSeconds(1));
        delivery.advance(attempt);
        assertActive(id);
        assertEquals(1, deliveries(attempt, "state='pending'"));
        assertEquals(0, ticketReads());

        at(deadline);
        delivery.advance(attempt);
        assertEquals(0, ticketReads());
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals("tracker_rate_limited", store.load(id).reason());
        assertEquals(1, deliveries(attempt, "state='refused' AND reason='tracker_rate_limited'"));
    }

    private void advanceWithTicketRead(UUID attempt) {
        forge.resetRequests();
        delivery.advance(attempt);
        assertTrue(ticketReads() > 0, "expected a ticket read on the due retry");
    }

    @Test
    void threeHoursFromTheFirstFailureIsOnlyTwoFromTheLatestRead() throws Exception {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);
        Instant start = Instant.now();
        outage();

        at(start);
        observeFailedRead(attempt, id);
        assertTrue(unread.mustWait(attempt, "tracker_unavailable"));
        at(start.plus(1, ChronoUnit.HOURS));
        observeFailedRead(attempt, id);
        assertTrue(unread.mustWait(attempt, "tracker_unavailable"));
        at(start.plus(3, ChronoUnit.HOURS));
        observeFailedRead(attempt, id);
        assertFalse(unread.mustWait(attempt, "tracker_unavailable"));
    }

    private void observeFailedRead(UUID attempt, String id) {
        forge.resetRequests();
        assertEquals("tracker_unavailable", unread.observe(attempt, store.load(id)).evidence().failure());
        assertTrue(ticketReads() > 0);
    }

    @Test
    void aPendingBuildGetsTwoHoursAfterThreeHoursWithoutARead() throws Throwable {
        String id = admit("autonomous", TICKET);
        register(id);
        UUID attempt = store.load(id).progress().attemptId();

        failThroughDeadline(dispatcher::drain, () -> {
            assertActive(id);
            assertEquals(attempt, store.load(id).progress().attemptId());
            assertEquals(1, waitingBuilds(id));
            assertEquals(0, runCount(id));
        });

        assertStopped(id);
        assertEquals(1, count("SELECT count(*) FROM work_run_effect WHERE attempt_id=?"
                + " AND state='refused' AND reason='tracker_unavailable'", attempt));
        assertEquals(0, runCount(id));
    }

    @Test
    void aPendingDeliveryGetsTwoHoursAfterThreeHoursWithoutARead() throws Throwable {
        String id = buildForVerification("autonomous");
        UUID attempt = verify(id);

        failThroughDeadline(() -> delivery.advance(attempt), () -> {
            assertActive(id);
            assertEquals(1, deliveries(attempt, "state='pending' AND permit IS NULL"));
            assertTrue(permits.isEmpty());
        });

        assertStopped(id);
        assertEquals(1, deliveries(attempt, "state='refused' AND reason='tracker_unavailable' AND permit IS NULL"));
        assertTrue(permits.isEmpty());
    }

    private void failThroughDeadline(Runnable check, Executable assertPending) throws Throwable {
        Instant start = Instant.now();
        at(start);
        outage();
        forge.resetRequests();
        check.run();
        int reads = ticketReads();
        assertTrue(reads > 0);
        assertPending.execute();

        at(start.plusSeconds(30));
        check.run();
        assertEquals(reads, ticketReads());
        assertPending.execute();

        Instant secondFailure = start.plus(3, ChronoUnit.HOURS);
        for (int minute = 0; minute <= 120; minute++) {
            at(secondFailure.plus(minute, ChronoUnit.MINUTES));
            check.run();
            int after = ticketReads();
            assertTrue(after > reads, "expected a tracker read at minute " + minute);
            reads = after;
            if (minute < 120) {
                assertPending.execute();
            }
        }
    }

    private void assertStopped(String id) {
        assertEquals("stopped", store.load(id).workflowStatus());
        assertEquals("tracker_unavailable", store.load(id).reason());
    }
}
