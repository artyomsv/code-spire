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
 * The sign of life of the checks that a worker runs (artyomsv/code-spire#677), and of its host (artyomsv/code-spire#680). They
 * go with the heartbeat of the leases ({@link WorkspaceLeases#heartbeat}), and a worker counts as alive only when all were
 * written.
 */
@ApplicationScoped
public class CheckHeartbeat {

    private static final Logger LOG = Logger.getLogger(CheckHeartbeat.class);

    /** As for a lease: a write that hangs must not silence every later one. */
    private static final int STATEMENT_TIMEOUT_SECONDS = 5;

    private static final String CHECKS =
            "UPDATE runworker.work_verify SET owner_seen_at = now() WHERE owner_id = ? AND state = 'running'";

    /** Also with no work here: another host may ask whether this one still comes back for a publication. */
    private static final String HOST = "UPDATE runworker.run_host SET seen_at = now() WHERE host = ?";

    @Inject
    DataSource dataSource;

    @Inject
    RunHost host;

    /** Whether the last write failed, so an outage is logged once. */
    private final AtomicBoolean isDegraded = new AtomicBoolean();

    /** @return whether the database ran the writes, also when this worker runs no check */
    boolean isWritten(String ownerId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement checks = c.prepareStatement(CHECKS);
                PreparedStatement ofTheHost = c.prepareStatement(HOST)) {
            write(checks, ownerId);
            if (host.isNamed()) {
                write(ofTheHost, host.id());
            }
            isDegraded.set(false);
            return true;
        } catch (SQLException failure) {
            if (isDegraded.compareAndSet(false, true)) {
                LOG.error("the sign of life of the running checks and of this host could not be written; while this lasts another"
                        + " worker may end what they do", WithoutText.of(failure));
            }
            return false;
        }
    }

    private static void write(PreparedStatement sign, String name) throws SQLException {
        sign.setQueryTimeout(STATEMENT_TIMEOUT_SECONDS);
        sign.setString(1, name);
        sign.executeUpdate();
    }
}
