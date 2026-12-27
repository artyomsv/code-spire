package dev.codespire.orchestrator.factory;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * A seat's rest on its vendor's limit: written by a run's 429 and by an operator without ever shortening a longer rest,
 * and read back as the seat's return time and as the health of one harness's seats. Every
 * rest is written here; {@link HarnessCredentialPool} only passes over a member that rests.
 */
@ApplicationScoped
public class SeatRestStore {

    /** The pool's category, so a rest reads in the log as it did before this moved out of the pool. */
    private static final Logger LOG = Logger.getLogger(HarnessCredentialPool.class);

    private static final String REST_KEEPING_LONGER = """
            UPDATE harness_credential
               SET rate_limited_until = GREATEST(
                       CASE WHEN rate_limited_until > now() THEN rate_limited_until END,
                       COALESCE(?, now() + make_interval(secs => ?))),
                   exhausted_at = now(), updated_at = now()
             WHERE id = ? AND rejected_at IS NULL
            RETURNING rate_limited_until
            """;

    @Inject
    DataSource dataSource;

    /**
     * How long a member rests when nobody said for how long. Bounded, because an unstated limit is still a promise that
     * capacity returns. Added to the DATABASE's clock, like every other time on the row.
     */
    @ConfigProperty(name = "spire.run.credential-rate-limit-default-seconds", defaultValue = "900")
    long defaultRateLimitSeconds;

    /** A seat's name and the time it is resting until, if it rests now. */
    public record SeatRest(String label, String type, Instant restingUntil) {
    }

    /**
     * The provider's own 429 rests this member until {@code until}, or for the default time when that is null. A rest
     * still running is never shortened. Seats are shared by concurrent runs, and a later run's
     * limit whose newest numbers name no believable reset must not cut a three-day rest to the default, nor an
     * operator's longer rest.
     *
     * @return whether a member was marked: false for an unknown id, and for a refused member, which cannot also rest
     */
    public boolean markRateLimitedKeepingLonger(UUID id, Instant until) {
        try (Connection c = dataSource.getConnection()) {
            return markRateLimitedKeepingLonger(c, id, until);
        } catch (SQLException e) {
            throw new IllegalStateException("The harness credential " + id + " could not be updated", e);
        }
    }

    /**
     * {@link #markRateLimitedKeepingLonger(UUID, Instant)} on the caller's connection, so the rest commits or rolls
     * back with the caller's own write ({@link SeatRestClaims}: a run's claim on its rest).
     */
    public boolean markRateLimitedKeepingLonger(Connection c, UUID id, Instant until) throws SQLException {
        return rest(c, id, until).isPresent();
    }

    /**
     * An operator rests a member for the default time, or longer when it already rests longer.
     *
     * @return when it comes back; empty for an unknown id and for a refused member, which cannot also rest
     */
    public Optional<Instant> restKeepingLonger(UUID id) {
        try (Connection c = dataSource.getConnection()) {
            return rest(c, id, null);
        } catch (SQLException e) {
            throw new IllegalStateException("The harness credential " + id + " could not be updated", e);
        }
    }

    private Optional<Instant> rest(Connection c, UUID id, Instant until) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(REST_KEEPING_LONGER)) {
            ps.setObject(1, until == null ? null : Timestamp.from(until));
            ps.setObject(2, (double) defaultRateLimitSeconds);
            ps.setObject(3, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                LOG.warnf("harness credential %s is rate limited; the pool will rotate past it", id);
                return Optional.of(rs.getTimestamp("rate_limited_until").toInstant());
            }
        }
    }

    /** The rest of a seat; empty for an API key or an unknown id. */
    public Optional<SeatRest> seatRest(UUID id) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT label, type,
                       CASE WHEN rejected_at IS NULL AND rate_limited_until > now() THEN rate_limited_until END AS resting_until
                  FROM harness_credential WHERE id = ? AND auth_mode = 'SUBSCRIPTION'
                """)) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new SeatRest(rs.getString("label"), rs.getString("type"),
                        SeatUsageStore.instant(rs, "resting_until"))) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("The rest of harness credential " + id + " could not be read", e);
        }
    }

    /** How many seats of this harness can serve a run, how many rest and when the first returns. */
    public PoolHealth seatHealth(String harness) {
        try (Connection c = dataSource.getConnection()) {
            return PoolHealth.readSeats(c, harness);
        } catch (SQLException e) {
            throw new IllegalStateException("The seats of " + harness + " could not be read", e);
        }
    }
}
