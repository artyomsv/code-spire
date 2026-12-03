package dev.codespire.orchestrator.factory;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;

/**
 * A rate-limited run rests its seat once (PR #485 review). The run's claim ({@code factory_run.credential_feedback_at},
 * V126) and the seat's rest commit in one transaction: a replay after the vendor's reset finds the claim and rests
 * nothing, and a crash or a failed rest write rolls the claim back with the rest, so a redelivery still rests once.
 */
@ApplicationScoped
public class SeatRestClaims {

    private static final String CLAIM = """
            UPDATE factory_run SET credential_feedback_at = now()
             WHERE run_id = ? AND credential_feedback_at IS NULL
            """;

    @Inject
    DataSource dataSource;

    @Inject
    HarnessCredentialPool pool;

    /**
     * Rests the seat for this run unless the run already claimed its rest.
     *
     * @return whether the seat was rested now: false for a claimed run, and for a seat the pool would not mark
     * @throws IllegalStateException when the claim or the rest could not be written; neither was kept
     */
    public boolean restOnce(String runId, UUID seat, Instant until) {
        try (Connection c = dataSource.getConnection()) {
            c.setAutoCommit(false);
            try {
                boolean rested = claim(c, runId) && pool.markRateLimitedKeepingLonger(c, seat, until);
                c.commit();
                return rested;
            } catch (SQLException | RuntimeException e) {
                c.rollback();
                throw e;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("run " + runId + ": the rest of seat " + seat
                    + " could not be recorded and nothing was claimed, so a redelivery rests it", e);
        }
    }

    private static boolean claim(Connection c, String runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(CLAIM)) {
            ps.setString(1, runId);
            return ps.executeUpdate() == 1;
        }
    }
}
