package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.buildstore.BuildStoreHealth;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * A delivery of a build that is in a build store. While the store gives no answer the delivery waits, with a reason on its
 * row: no permit is sent, and nothing is stopped or cancelled.
 */
@ApplicationScoped
public class WorkDeliveryStores {

    /** On {@code work_delivery_effect.reason}. The bell reads it. */
    static final String REASON = "build_store_unavailable";

    private static final Logger LOG = Logger.getLogger(WorkDeliveryStores.class);

    @Inject
    DataSource dataSource;

    @Inject
    BuildStoreHealth health;

    @Inject
    EncryptionService encryption;

    @Inject
    ObjectMapper mapper;

    /** Asked before a permit is made. @return whether this delivery must wait */
    boolean mustWait(UUID attempt, String runId) {
        Optional<UUID> store = storeOf(runId);
        if (store.isEmpty() || health.isAnswering(store.orElseThrow(), runId)) {
            return false;
        }
        note(attempt);
        return true;
    }

    /** The run worker had no answer and claimed nothing: its permit is taken back, and a later pass sends another. */
    public void onUnavailable(RunWorkStoreUnavailable unanswered) {
        storeOf(unanswered.runId()).ifPresent(health::notAnswering);
        boolean isBack = QuarkusTransaction.requiringNew().call(() -> takenBack(unanswered));
        LOG.infof("Run %s: the run worker had no answer from the build store; its delivery %s", unanswered.runId(),
                isBack ? "waits" : "is not the one that it asked for, so nothing changed");
    }

    private Optional<UUID> storeOf(String runId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT held_store_id FROM factory_run WHERE run_id = ?")) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getObject(1, UUID.class)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw WorkSourceRegistry.database(e);
        }
    }

    /** Only on a change: a delivery that waits comes here on every pass. The sweep of the bell finds the reason. */
    private void note(UUID attempt) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE work_delivery_effect SET reason = ? WHERE attempt_id = ? AND state = 'pending'"
                        + " AND reason IS DISTINCT FROM ?")) {
            ps.setString(1, REASON);
            ps.setObject(2, attempt);
            ps.setString(3, REASON);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw WorkSourceRegistry.database(e);
        }
    }

    /**
     * Only the permit that the message names: a late message about an earlier one must not take back a permit that a run
     * worker is using now. The item is locked before the delivery, as every other writer does.
     */
    private boolean takenBack(RunWorkStoreUnavailable unanswered) {
        try (Connection c = dataSource.getConnection()) {
            lockItem(c, unanswered);
            if (!isPermit(c, unanswered)) {
                return false;
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE work_delivery_effect SET state = 'pending', reason = ?"
                    + " WHERE attempt_id = ? AND state = 'publishing'")) {
                ps.setString(1, REASON);
                ps.setObject(2, unanswered.attemptId());
                return ps.executeUpdate() == 1;
            }
        } catch (SQLException e) {
            throw WorkSourceRegistry.database(e);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read a publication permit", e);
        }
    }

    private static void lockItem(Connection c, RunWorkStoreUnavailable unanswered) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM work_item WHERE id = (SELECT work_item_id FROM"
                + " work_delivery_effect WHERE attempt_id = ?) FOR NO KEY UPDATE")) {
            ps.setObject(1, unanswered.attemptId());
            ps.executeQuery().close();
        }
    }

    private boolean isPermit(Connection c, RunWorkStoreUnavailable unanswered) throws SQLException, IOException {
        try (PreparedStatement ps = c.prepareStatement("SELECT permit FROM work_delivery_effect WHERE attempt_id = ?"
                + " AND run_id = ? AND state = 'publishing' FOR UPDATE")) {
            ps.setObject(1, unanswered.attemptId());
            ps.setString(2, unanswered.runId());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return false;
                }
                RunCommand.PublishWorkRun sent = mapper.readValue(encryption.decrypt(rs.getBytes(1),
                        "work-delivery-permit:" + unanswered.attemptId()), RunCommand.PublishWorkRun.class);
                return sent.permit().issuedAt().equals(unanswered.permitIssuedAt());
            }
        }
    }
}
