package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A 429 rests its seat once per run, on real rows (PR #485 review). The gate is the run's claim, committed with the
 * rest ({@link SeatRestClaims}): a replay after the vendor's reset leaves a recovered seat serving, and a rest that
 * failed to write leaves no claim, so the redelivery rests.
 */
@QuarkusTest
class SeatRestOncePerRunTest {

    @Inject HarnessCredentialPool pool;
    @Inject FactoryRunProjection projection;
    @Inject RunResultSaga saga;
    @Inject DataSource dataSource;

    private final List<UUID> added = new ArrayList<>();

    @AfterEach
    void removeOurSeats() {
        for (UUID id : added) {
            pool.remove(id);
            pool.delete(id);
        }
        added.clear();
    }

    @Test
    void theFirstDeliveryRestsTheSeat() throws SQLException {
        UUID seat = seat();

        saga.on(limited(runOn(seat)));

        assertTrue(restingUntil(seat).isAfter(Instant.now()), "the run that ended limited rests its seat");
    }

    @Test
    void aReplayAfterTheRestExpiredDoesNotRestAgain() throws SQLException {
        UUID seat = seat();
        String runId = runOn(seat);
        saga.on(limited(runId));
        expireRest(seat);

        saga.on(limited(runId));

        assertTrue(restingUntil(seat).isBefore(Instant.now()),
                "a replayed failure of a run that already ended must not rest the recovered seat again");
    }

    /** With no reset headers a replay used to start a new default rest from now, extending the running one. */
    @Test
    void aReplayDuringTheRestDoesNotExtendIt() throws SQLException {
        UUID seat = seat();
        String runId = runOn(seat);
        saga.on(limited(runId));
        Instant first = restingUntil(seat);

        saga.on(limited(runId));

        assertEquals(first, restingUntil(seat), "a replay leaves the running rest exactly as it was");
    }

    /** The first delivery's run was projected, then its rest write failed: the claim rolled back with it. */
    @Test
    void aFailedRestWriteLeavesNoClaimSoTheRedeliveryRests() throws SQLException {
        UUID seat = seat();
        String runId = runOn(seat);
        projection.apply(limited(runId));

        assertThrows(IllegalStateException.class, () -> claimsWhoseRestFails().restOnce(runId, seat, null));
        assertEquals(Instant.EPOCH, restingUntil(seat), "the failed write rested nothing");

        saga.on(limited(runId));

        assertTrue(restingUntil(seat).isAfter(Instant.now()), "no claim was kept, so the redelivery rests the seat");
    }

    @Test
    void anotherRunOnTheSameSeatStillRests() throws SQLException {
        UUID seat = seat();
        saga.on(limited(runOn(seat)));
        expireRest(seat);

        saga.on(limited(runOn(seat)));

        assertTrue(restingUntil(seat).isAfter(Instant.now()), "a second run's own limit is new evidence");
    }

    private UUID seat() throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            UUID id = pool.addSubscription(c, "TEST-seat-once-" + UUID.randomUUID(), "codex",
                    "{\"auth_mode\":\"TEST\",\"tokens\":{\"account_id\":\"TEST-account-" + UUID.randomUUID() + "\"}}");
            added.add(id);
            return id;
        }
    }

    private String runOn(UUID seat) {
        String runId = "run::github:TEST-acme/app:seat-once-" + UUID.randomUUID() + ":1";
        projection.queued(new FactoryRunProjection.QueuedRun(runId, "codex", "TEST-RUN-MODEL", "main",
                "abc1234", "spire/x", "spire-bot", seat), null, null);
        return runId;
    }

    /** The real claim on the real database, with a pool whose rest write fails after the claim was written. */
    private SeatRestClaims claimsWhoseRestFails() {
        SeatRestClaims claims = new SeatRestClaims();
        claims.dataSource = dataSource;
        claims.pool = new HarnessCredentialPool() {
            @Override
            public boolean markRateLimitedKeepingLonger(Connection c, UUID id, Instant until) throws SQLException {
                throw new SQLException("TEST-rest-write-failure");
            }
        };
        return claims;
    }

    private static RunResult.RunFailed limited(String runId) {
        return new RunResult.RunFailed(runId, "CREDENTIAL_RATE_LIMITED", "TEST-429", true, null, List.of());
    }

    private void expireRest(UUID seat) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE harness_credential SET rate_limited_until = now() - interval '1 minute' WHERE id = ?")) {
            ps.setObject(1, seat);
            ps.executeUpdate();
        }
    }

    private Instant restingUntil(UUID seat) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT rate_limited_until FROM harness_credential WHERE id = ?")) {
            ps.setObject(1, seat);
            try (ResultSet rs = ps.executeQuery()) {
                Timestamp until = rs.next() ? rs.getTimestamp(1) : null;
                return until == null ? Instant.EPOCH : until.toInstant();
            }
        }
    }
}
