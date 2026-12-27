package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.store.HeldObjectName;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.encryption.KeptWorkCipher;
import dev.codespire.runtime.RuntimeType;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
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
                SELECT store_id,object_key,data_key FROM runworker.work_run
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
        return new HeldObject(runId, row.getObject(1, UUID.class), row.getString(2), key);
    }

    /** Where the store has the build of this run. Empty until the store confirmed the object: only then is it read. */
    Optional<HeldObject.Place> confirmed(String runId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT store_id,object_key FROM runworker.work_run WHERE run_id=? AND stored_at IS NOT NULL")) {
            ps.setString(1, runId);
            try (ResultSet row = ps.executeQuery()) {
                return row.next() ? Optional.of(new HeldObject.Place(row.getObject(1, UUID.class), row.getString(2)))
                        : Optional.empty();
            }
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    /** Whether a build store has this build, and it is one of this arm that nobody released yet. */
    boolean isKeptBy(String runId, RuntimeType arm) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT 1 FROM runworker.work_run
                WHERE run_id=? AND held_by=? AND stored_at IS NOT NULL AND released_at IS NULL
                """)) {
            ps.setString(1, runId);
            ps.setString(2, arm.name());
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    /** Whether a build store has this build, and another arm holds it. Only a worker of that arm reads it. */
    boolean isOfAnotherArm(String runId, RuntimeType arm) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM runworker.work_run WHERE run_id=? AND held_by<>? AND stored_at IS NOT NULL")) {
            ps.setString(1, runId);
            ps.setString(2, arm.name());
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    /** The size with which the store confirmed the object of this build. Empty until then. */
    OptionalLong storedBytes(String runId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT stored_bytes FROM runworker.work_run WHERE run_id=? AND stored_at IS NOT NULL")) {
            ps.setString(1, runId);
            try (ResultSet row = ps.executeQuery()) {
                return row.next() ? OptionalLong.of(row.getLong(1)) : OptionalLong.empty();
            }
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    /** Whether the store confirmed the object of this build longer ago than this, by the clock of the database. */
    boolean wasStoredBefore(String runId, Duration age) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM runworker.work_run WHERE run_id=? AND stored_at < now() - (? * interval '1 second')")) {
            ps.setString(1, runId);
            ps.setLong(2, age.toSeconds());
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    /**
     * The store confirmed the object, with this size. From here the build counts as one in the store.
     *
     * @return false when the row does not wait for it: it names no object, was confirmed before, or was released
     */
    boolean stored(String runId, long bytes) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE runworker.work_run SET stored_at=now(),stored_bytes=?
                WHERE run_id=? AND store_id IS NOT NULL AND stored_at IS NULL AND released_at IS NULL
                """)) {
            ps.setLong(1, bytes);
            ps.setString(2, runId);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    /**
     * Objects of released builds, whoever released them and however: the least recently tried first, each stamped as
     * tried now. An object whose store this worker does not know waits: nobody here could delete it.
     */
    List<Owed> owedDeletes() {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                WITH due AS (
                    SELECT w.run_id FROM runworker.work_run w JOIN runworker.build_store s ON s.id=w.store_id AND s.deleted_at IS NULL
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
