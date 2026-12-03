package dev.codespire.orchestrator.factory;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A seat's rest on its vendor's limit (seat limits): a later limit never shortens a longer rest, and a resting seat is
 * passed over. Moved out of {@link HarnessCredentialPoolTest} with the writes it proves; the same pool setup applies.
 */
@QuarkusTest
class SeatRestStoreTest {

    @Inject
    HarnessCredentialPool pool;

    @Inject
    SeatRestStore rests;

    @Inject
    DataSource dataSource;

    /** Only this suite's members are enabled, as in {@link HarnessCredentialPoolTest}. */
    @BeforeEach
    void onlyOurMembers() {
        sql("UPDATE harness_credential SET enabled = FALSE");
    }

    /** Leave no exhausted pool behind, as in {@link HarnessCredentialPoolTest}. */
    @AfterEach
    void leaveNoExhaustedPool() {
        sql("UPDATE harness_credential SET enabled = FALSE");
    }

    private UUID member(String suffix) {
        return pool.add("TEST-pool-" + suffix + "-" + UUID.randomUUID(), "openai",
                "https://api.openai.com", "TEST-agent-key-" + suffix).id();
    }

    private HarnessCredentialPool.MemberView view(UUID id) {
        return pool.list().stream().filter(m -> m.id().equals(id)).findFirst().orElseThrow();
    }

    /** Concurrent runs share a seat: a later 429 with an earlier reset, or none, must not shorten a longer rest. */
    @Test
    void aLaterLimitNeverShortensALongerRest() {
        UUID id = member("long-rest");
        Instant longer = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
        pool.markRateLimited(id, longer);

        rests.markRateLimitedKeepingLonger(id, Instant.now().plus(1, ChronoUnit.HOURS));
        assertEquals(longer, view(id).rateLimitedUntil(), "an earlier reset leaves the longer rest");

        rests.markRateLimitedKeepingLonger(id, null);
        assertEquals(longer, view(id).rateLimitedUntil(), "no stated reset leaves the longer rest too");
    }

    @Test
    void aLaterLimitStillExtendsAShorterRestAndRestsAFreeMember() {
        UUID id = member("short-rest");
        pool.markRateLimited(id, Instant.now().plus(1, ChronoUnit.HOURS));
        Instant longer = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);

        rests.markRateLimitedKeepingLonger(id, longer);
        assertEquals(longer, view(id).rateLimitedUntil());

        UUID free = member("free");
        Instant until = Instant.now().plus(5, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
        assertTrue(rests.markRateLimitedKeepingLonger(free, until));
        assertEquals(until, view(free).rateLimitedUntil());
    }

    /** A rest that has already ended is no rest: the new limit stands even if it ends sooner than the old one did. */
    @Test
    void anEndedRestDoesNotKeepALaterEndThanTheNewLimit() {
        UUID id = member("ended-rest");
        sql("UPDATE harness_credential SET rate_limited_until = now() - interval '1 hour' WHERE id = '" + id + "'");
        Instant until = Instant.now().plus(30, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.SECONDS);

        rests.markRateLimitedKeepingLonger(id, until);

        assertEquals(until, view(id).rateLimitedUntil());
    }


    /** A seat resting on a vendor limit is passed over for the next seat. */
    @Test
    void aRestingSeatIsSkippedForTheNextSeat() throws SQLException {
        UUID first;
        UUID second;
        try (Connection c = dataSource.getConnection()) {
            first = pool.addSubscription(c, "TEST-pool-seat-1-" + UUID.randomUUID(), "codex", seatFile());
            second = pool.addSubscription(c, "TEST-pool-seat-2-" + UUID.randomUUID(), "codex", seatFile());
        }
        try {
            pool.markRateLimited(first, Instant.now().plus(1, ChronoUnit.HOURS));

            assertEquals(second, pool.selectSubscription("codex").orElseThrow().id());
            assertEquals(second, pool.selectSubscription("codex").orElseThrow().id());
        } finally {
            for (UUID id : new UUID[] {first, second}) {
                pool.remove(id);
                pool.delete(id);
            }
        }
    }

    private static String seatFile() {
        return "{\"auth_mode\":\"TEST\",\"tokens\":{\"account_id\":\"TEST-account-" + UUID.randomUUID() + "\"}}";
    }

    private void sql(String statement) {
        try (Connection c = dataSource.getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate(statement);
        } catch (SQLException e) {
            throw new IllegalStateException("setup failed: " + statement, e);
        }
    }
}
