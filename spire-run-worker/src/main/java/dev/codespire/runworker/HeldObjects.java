package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.store.HeldObjectName;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.encryption.KeptWorkCipher;
import dev.codespire.runtime.RunRuntime;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;

/** What {@code runworker.work_run} says about the objects of finished builds. It calls no store. */
@ApplicationScoped
public class HeldObjects {

    /** How many rows one pass takes, and how long a row that was tried waits for its next turn. */
    static final int BATCH = 20;

    @Inject
    DataSource dataSource;

    @Inject
    EncryptionService encryption;

    /** Only for its name: the disk of a build is removed by a worker of the arm that holds it. */
    @Inject
    RunRuntime runtime;

    /** An object that is to be deleted. */
    record Owed(String runId, UUID storeId, String name) {
    }

    /**
     * Names the object of a build in the claim's own transaction, before anything exists: an object without a row that
     * names it would never be deleted. A build whose store this worker does not know gets no object and stays on the disk.
     */
    void assign(Connection claim, RunCommand.ExecuteWorkRun command) throws SQLException {
        if (command.store() == null || !BuildStores.isKnown(claim, command.store().id())) {
            return;
        }
        String runId = command.runId();
        byte[] key = encryption.encrypt(KeptWorkCipher.newKey().getBytes(StandardCharsets.UTF_8), aadOf(runId));
        try (PreparedStatement ps = claim.prepareStatement(
                "UPDATE runworker.work_run SET store_id=?,object_key=?,data_key=? WHERE run_id=?")) {
            ps.setObject(1, command.store().id());
            ps.setString(2, HeldObjectName.of(runId));
            ps.setBytes(3, key);
            ps.setString(4, runId);
            ps.executeUpdate();
        }
    }

    /** Empty when the build was never meant for a build store. */
    Optional<HeldObject> find(String runId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT store_id,object_key,data_key,stored_at IS NOT NULL FROM runworker.work_run
                WHERE run_id=? AND store_id IS NOT NULL
                """)) {
            ps.setString(1, runId);
            try (ResultSet row = ps.executeQuery()) {
                return row.next() ? Optional.of(object(runId, row)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    private HeldObject object(String runId, ResultSet row) throws SQLException {
        String key = new String(encryption.decrypt(row.getBytes(3), aadOf(runId)), StandardCharsets.UTF_8);
        return new HeldObject(runId, row.getObject(1, UUID.class), row.getString(2), key, row.getBoolean(4));
    }

    /**
     * Builds of this arm that are in the store and still on the disk too: the least recently tried first, each stamped
     * as tried now. Only a build that still waits: the disk of a finished one goes with its release.
     */
    List<String> owedDrops() {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                WITH due AS (
                    SELECT run_id FROM runworker.work_run
                    WHERE stored_at IS NOT NULL AND handoff_dropped_at IS NULL AND state IN ('ready','publishing')
                        AND held_by=?
                    ORDER BY release_checked_at NULLS FIRST LIMIT ? FOR UPDATE SKIP LOCKED)
                UPDATE runworker.work_run w SET release_checked_at=now() FROM due WHERE w.run_id=due.run_id
                RETURNING w.run_id
                """)) {
            ps.setString(1, runtime.type().name());
            ps.setInt(2, BATCH);
            List<String> runs = new ArrayList<>();
            try (ResultSet rows = ps.executeQuery()) {
                while (rows.next()) {
                    runs.add(rows.getString(1));
                }
            }
            return List.copyOf(runs);
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    void dropped(String runId) {
        stamp("UPDATE runworker.work_run SET handoff_dropped_at=now() WHERE run_id=? AND stored_at IS NOT NULL", runId);
    }

    /**
     * Objects of released builds, whoever released them and however: the least recently tried first, each stamped as
     * tried now. An object whose store this worker does not know waits: nobody here could delete it.
     */
    List<Owed> owedDeletes() {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                WITH due AS (
                    SELECT w.run_id FROM runworker.work_run w JOIN runworker.build_store s ON s.id=w.store_id
                    WHERE w.released_at IS NOT NULL AND w.object_deleted_at IS NULL
                    ORDER BY w.object_checked_at NULLS FIRST,w.released_at LIMIT ? FOR UPDATE OF w SKIP LOCKED)
                UPDATE runworker.work_run w SET object_checked_at=now() FROM due WHERE w.run_id=due.run_id
                RETURNING w.run_id,w.store_id,w.object_key
                """)) {
            ps.setInt(1, BATCH);
            List<Owed> owed = new ArrayList<>();
            try (ResultSet rows = ps.executeQuery()) {
                while (rows.next()) {
                    owed.add(new Owed(rows.getString(1), rows.getObject(2, UUID.class), rows.getString(3)));
                }
            }
            return List.copyOf(owed);
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    void deleted(String runId) {
        stamp("UPDATE runworker.work_run SET object_deleted_at=now() WHERE run_id=? AND released_at IS NOT NULL", runId);
    }

    private void stamp(String sql, String runId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, runId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    private static String aadOf(String runId) {
        return "held-work:" + runId + ":data-key";
    }

    private static IllegalStateException failed(SQLException e) {
        return new IllegalStateException("The object of a finished build could not be read or recorded", e);
    }
}
