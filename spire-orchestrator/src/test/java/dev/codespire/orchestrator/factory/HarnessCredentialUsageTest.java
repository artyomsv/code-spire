package dev.codespire.orchestrator.factory;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the pool keeps of a seat's reported usage, and the seat questions it answers. Placeholders only. */
@QuarkusTest
class HarnessCredentialUsageTest {

    private static final String USED = "x-codex-primary-used-percent";

    @Inject HarnessCredentialPool pool;
    @Inject DataSource dataSource;

    /** Only this suite's seats are enabled, so a count is about what this test put in the pool. */
    @BeforeEach
    void onlyOurSeats() throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            st.executeUpdate("UPDATE harness_credential SET enabled = FALSE WHERE auth_mode = 'SUBSCRIPTION'");
        }
    }

    private UUID seat(String label) throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            return pool.addSubscription(c, label + "-" + UUID.randomUUID(), "codex",
                    "{\"auth_mode\":\"TEST\",\"tokens\":{\"account_id\":\"TEST-account-" + UUID.randomUUID() + "\"}}");
        }
    }

    private HarnessCredentialPool.SeatUsage usageRow(UUID id) {
        return pool.seatUsage().stream().filter(s -> s.id().equals(id)).findFirst().orElseThrow();
    }

    @Test
    void aReportIsStoredAndRead() throws SQLException {
        UUID seat = seat("TEST-seat-1");
        Instant t2 = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        assertTrue(pool.recordUsage(seat, t2, Map.of(USED, 40.0)));

        assertEquals(Map.of(USED, 40.0), usageRow(seat).usageNumbers());
        assertEquals(t2, usageRow(seat).usageObservedAt());
        assertEquals(Map.of(USED, 40.0), pool.usageOf(seat).orElseThrow().numbers());
        assertEquals(t2, pool.usageOf(seat).orElseThrow().observedAt());
    }

    @Test
    void anOlderReportIsNotStored() throws SQLException {
        UUID seat = seat("TEST-seat-1");
        Instant t2 = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        assertTrue(pool.recordUsage(seat, t2, Map.of(USED, 40.0)));
        assertFalse(pool.recordUsage(seat, t2.minusSeconds(60), Map.of(USED, 10.0)));

        assertEquals(Map.of(USED, 40.0), pool.usageOf(seat).orElseThrow().numbers());
    }

    @Test
    void aSeatWithNoReportHasNoUsage() throws SQLException {
        UUID seat = seat("TEST-seat-1");

        assertTrue(pool.usageOf(seat).isEmpty());
        assertTrue(usageRow(seat).usageNumbers().isEmpty());
    }

    @Test
    void seatUsageListsSeatsOnly() throws SQLException {
        UUID seat = seat("TEST-seat-1");
        UUID key = pool.add("TEST-key-1-" + UUID.randomUUID(), "openai", "https://api.openai.com", "TEST-key").id();
        try {
            assertTrue(pool.seatUsage().stream().anyMatch(s -> s.id().equals(seat)));
            assertFalse(pool.seatUsage().stream().anyMatch(s -> s.id().equals(key)));
        } finally {
            pool.remove(key);
        }
    }

    @Test
    void seatRestNamesTheLabelAndTime() throws SQLException {
        UUID seat = seat("TEST-seat-1");
        UUID key = pool.add("TEST-key-1-" + UUID.randomUUID(), "openai", "https://api.openai.com", "TEST-key").id();
        Instant t = Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);
        try {
            assertEquals(null, pool.seatRest(seat).orElseThrow().restingUntil());

            pool.markRateLimited(seat, t);

            HarnessCredentialPool.SeatRest rest = pool.seatRest(seat).orElseThrow();
            assertTrue(rest.label().startsWith("TEST-seat-1"));
            assertEquals("codex", rest.type());
            assertEquals(t, rest.restingUntil());
            assertTrue(pool.seatRest(key).isEmpty(), "a key is not a seat");
        } finally {
            pool.remove(key);
        }
    }

    @Test
    void seatHealthCountsRestingSeats() throws SQLException {
        seat("TEST-seat-1");
        UUID second = seat("TEST-seat-2");
        Instant t = Instant.now().plus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MILLIS);
        pool.markRateLimited(second, t);

        PoolHealth health = pool.seatHealth("codex");

        assertEquals(2, health.members());
        assertEquals(1, health.resting());
        assertEquals(t, health.returnsAt());
    }
}
