package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

@QuarkusTest
@TestSecurity(user = "TEST-delivery-admin", roles = "spire-admin")
class WorkUnreadTicketGapIT extends WorkUnreadTicketFixture {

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
