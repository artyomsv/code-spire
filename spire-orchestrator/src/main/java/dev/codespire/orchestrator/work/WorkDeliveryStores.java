package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.orchestrator.buildstore.BuildStoreHealth;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * A delivery that needs a build store. Only the run worker knows whether the build is still on its disk, so each delivery
 * sends its first permit without a question. A run worker that can publish only from the store, and gets no answer from it,
 * gives that permit back. From then on the store is asked here first: while it gives no answer the delivery waits, with a
 * reason on its row. No permit is sent, and nothing is stopped or cancelled.
 *
 * <p>A run worker gives a permit back also when it could not make the publisher ready. That says nothing about the store:
 * no other item may wait for it, so the store counts as before, and the next permit goes out without a question to it.
 */
@ApplicationScoped
public class WorkDeliveryStores {

    /** On {@code work_delivery_effect.reason}. The bell reads it. */
    static final String REASON = "build_store_unavailable";

    /** The other reason of a delivery whose permit came back. {@link WorkAttentionRows} reads it. */
    static final String NOT_READY = "publisher_not_ready";

    private static final Logger LOG = Logger.getLogger(WorkDeliveryStores.class);

    @Inject
    DataSource dataSource;

    @Inject
    BuildStoreHealth health;

    @Inject
    WorkDeliveryPermits permits;

    /** Asked before a permit is made. @return whether this delivery must wait */
    boolean mustWait(UUID attempt, String runId) {
        Optional<UUID> store = reportedStoreOf(attempt);
        if (store.isEmpty() || health.isAnswering(store.orElseThrow(), runId)) {
            return false;
        }
        note(attempt);
        return true;
    }

    /** The run worker pushed nothing: its permit is taken back, and a later pass sends another. */
    public void onUnavailable(RunWorkStoreUnavailable unanswered) {
        boolean isBack = QuarkusTransaction.requiringNew().call(() -> takenBack(unanswered));
        // A late message about an earlier permit says nothing about the store as it is now.
        if (isBack && unanswered.blamesTheStore()) {
            storeOf(unanswered.runId()).ifPresent(health::notAnswering);
        }
        LOG.infof("Run %s: the run worker gave a permit back (%s); its delivery %s", unanswered.runId(),
                Objects.requireNonNullElse(reasonOf(unanswered), "another host has the build"),
                isBack ? "waits" : "is not the one that it asked for, so nothing changed");
    }

<<<<<<< HEAD
    /** Before taking any locks. Only the worker can probe its own disk. */
    boolean checkpointAvailable(String runId) {
        return runId == null || storeOf(runId).map(id -> health.hasCheckpoint(id, runId)).orElse(true);
    }

    /** Never the text of the message: a cause that this version does not know is no reason that a page has words for. */
=======
    /**
     * Never the text of the message: a cause that this version does not know is no reason that a page has words for. None when
     * another host has the build: that host may be at work, and {@link WorkDeliveryHosts} looks before the next permit.
     */
>>>>>>> spire-base-40dc438ea5e076ae65a95c69a0fa981df8add93f
    private static String reasonOf(RunWorkStoreUnavailable unanswered) {
        if (unanswered.blamesTheStore()) {
            return REASON;
        }
        return RunWorkStoreUnavailable.HELD_ELSEWHERE.equals(unanswered.cause()) ? null : NOT_READY;
    }

    /** The store of a delivery whose permit came back because that store was silent. Empty for every other delivery. */
    private Optional<UUID> reportedStoreOf(UUID attempt) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("SELECT r.held_store_id"
                + " FROM work_delivery_effect d JOIN factory_run r ON r.run_id = d.run_id WHERE d.attempt_id = ? AND d.reason = ?")) {
            ps.setObject(1, attempt);
            ps.setString(2, REASON);
            return store(ps);
        } catch (SQLException e) {
            throw WorkSourceRegistry.database(e);
        }
    }

    private Optional<UUID> storeOf(String runId) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT held_store_id FROM factory_run WHERE run_id = ?")) {
            ps.setString(1, runId);
            return store(ps);
        } catch (SQLException e) {
            throw WorkSourceRegistry.database(e);
        }
    }

    private static Optional<UUID> store(PreparedStatement ps) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            return rs.next() ? Optional.ofNullable(rs.getObject(1, UUID.class)) : Optional.empty();
        }
    }

    /**
     * The delivery steps aside for as long as an answer of the store counts. A pass takes only the oldest few, so without
     * this many that wait for one store would hold back every other delivery.
     */
    private void note(UUID attempt) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "UPDATE work_delivery_effect SET reason = ?, not_before = now() + INTERVAL '1 minute'"
                        + " WHERE attempt_id = ? AND state = 'pending'")) {
            ps.setString(1, REASON);
            ps.setObject(2, attempt);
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
            if (!permits.isCurrent(c, unanswered)) {
                return false;
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE work_delivery_effect SET state = 'pending', reason = ?,"
                    + " not_before = now() + INTERVAL '1 minute' WHERE attempt_id = ? AND state = 'publishing'")) {
                ps.setString(1, reasonOf(unanswered));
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
}
