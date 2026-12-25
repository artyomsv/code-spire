package dev.codespire.runworker;

import dev.codespire.secrets.WithoutText;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * The sign of life of the checks that a worker runs (artyomsv/code-spire#677). It goes with the heartbeat of the leases
 * ({@link WorkspaceLeases#heartbeat}), and a worker counts as alive only when both were written.
 */
@ApplicationScoped
public class CheckHeartbeat {

    private static final Logger LOG = Logger.getLogger(CheckHeartbeat.class);

    /** As for a lease: a write that hangs must not silence every later one. */
    private static final int STATEMENT_TIMEOUT_SECONDS = 5;

    @Inject
    DataSource dataSource;

    /** Whether the last write failed, so an outage is logged once. */
    private final AtomicBoolean isDegraded = new AtomicBoolean();

    /** @return whether the database ran the write, also when this worker runs no check */
    boolean isWritten(String ownerId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement statement = c.prepareStatement(
                "UPDATE runworker.work_verify SET owner_seen_at = now() WHERE owner_id = ? AND state = 'running'")) {
            statement.setQueryTimeout(STATEMENT_TIMEOUT_SECONDS);
            statement.setString(1, ownerId);
            statement.executeUpdate();
            isDegraded.set(false);
            return true;
        } catch (SQLException failure) {
            if (isDegraded.compareAndSet(false, true)) {
                LOG.error("the sign of life of the running checks could not be written; while this lasts another worker may end"
                        + " them", WithoutText.of(failure));
            }
            return false;
        }
    }
}
