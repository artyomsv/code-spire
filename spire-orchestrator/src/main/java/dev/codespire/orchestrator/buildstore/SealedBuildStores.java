package dev.codespire.orchestrator.buildstore;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.store.BuildStoreConnection;
import dev.codespire.contract.store.BuildStoresCurrent;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.objectstore.StoreConnection;
import dev.codespire.objectstore.StoreKeys;
import dev.codespire.objectstore.StoreLocation;
import dev.codespire.orchestrator.buildstore.BuildStoreRows.StoreRow;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * Build stores as a run worker gets them: encrypted for one message. A store whose saved keys cannot be read is left out,
 * and a build that would have used it stays on the disk.
 */
@ApplicationScoped
public class SealedBuildStores {

    private static final Logger LOG = Logger.getLogger(SealedBuildStores.class);

    private static final String ROW = "SELECT " + BuildStoreRows.STORE + ", s.revision FROM build_store s ";

    @Inject
    DataSource dataSource;

    @Inject
    BuildStoreCipher cipher;

    @Inject
    EncryptionService encryption;

    @Inject
    ObjectMapper mapper;

    /** A row and its revision, which a run worker compares with the one it has. */
    private record Versioned(StoreRow row, long revision) {
    }

    /**
     * What the setting says for a new build.
     *
     * @param sealed the store for the command, or null when its saved keys cannot be read
     */
    public record Selected(UUID id, SealedBuildStore sealed) {

        /** On the run while nobody else says why its build is on a disk. */
        public static final String KEYS_UNREADABLE = "keys_unreadable";

        /** Why the build will be on a disk although a store is selected, or null. */
        public String why() {
            return sealed == null ? KEYS_UNREADABLE : null;
        }
    }

    /**
     * The selected store for the command of this run, or empty for disk. The row is held to the end of the transaction:
     * the caller records that the run asked for it, and a delete must see that.
     */
    public Optional<Selected> selected(Connection c, String runId) throws SQLException {
        String sql = ROW + "JOIN build_store_selection c ON c.selected_id = s.id WHERE s.deleted_at IS NULL FOR SHARE OF s";
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            if (!rs.next()) {
                return Optional.empty();
            }
            Versioned store = versioned(rs);
            return Optional.of(new Selected(store.row().id(),
                    sealed(store, SealedBuildStore.aadForRun(runId)).orElse(null)));
        }
    }

    /** The store that has the finished build of {@code heldRunId}, for a command of {@code runId}; empty for disk. */
    public Optional<SealedBuildStore> holding(Connection c, String heldRunId, String runId) throws SQLException {
        String sql = ROW + "JOIN factory_run r ON r.held_store_id = s.id WHERE r.run_id = ? AND s.deleted_at IS NULL";
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, heldRunId);
            return sealed(ps, SealedBuildStore.aadForRun(runId));
        }
    }

    /** Every store with its keys, the retired ones too, and the ids of the deleted ones. */
    BuildStoresCurrent current() {
        List<SealedBuildStore> stores = new ArrayList<>();
        List<UUID> deleted = new ArrayList<>();
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT " + BuildStoreRows.STORE
                     + ", s.revision, s.deleted_at IS NOT NULL AS is_deleted FROM build_store s ORDER BY s.created_at, s.id");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                UUID id = rs.getObject("id", UUID.class);
                if (rs.getBoolean("is_deleted")) {
                    deleted.add(id);
                } else {
                    sealed(versioned(rs), SealedBuildStore.aadForList(id)).ifPresent(stores::add);
                }
            }
        } catch (SQLException e) {
            throw failed(e);
        }
        return new BuildStoresCurrent(stores, deleted);
    }

    /** How to call the store, or empty when it was deleted or its keys cannot be read. */
    Optional<StoreConnection> connection(UUID id) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(ROW + "WHERE s.id = ? AND s.deleted_at IS NULL")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                StoreRow row = BuildStoreRows.row(rs);
                return cipher.open(row).map(keys -> new StoreConnection(row.location(), keys));
            }
        } catch (SQLException e) {
            throw failed(e);
        }
    }

    private Optional<SealedBuildStore> sealed(PreparedStatement ps, String aad) throws SQLException {
        try (ResultSet rs = ps.executeQuery()) {
            return rs.next() ? sealed(versioned(rs), aad) : Optional.empty();
        }
    }

    private Optional<SealedBuildStore> sealed(Versioned store, String aad) {
        UUID id = store.row().id();
        Optional<StoreKeys> keys = cipher.open(store.row());
        if (keys.isEmpty()) {
            LOG.warnf("The saved keys of build store %s cannot be read, so no run worker gets them", id);
            return Optional.empty();
        }
        StoreLocation place = store.row().location();
        BuildStoreConnection open = new BuildStoreConnection(id, store.revision(), place.endpoint(), place.region(),
                place.bucket(), place.pathPrefix(), place.pathStyle(), keys.orElseThrow().accessKey(),
                keys.orElseThrow().secretKey());
        try {
            return Optional.of(new SealedBuildStore(id, store.revision(),
                    encryption.encryptString(mapper.writeValueAsString(open), aad)));
        } catch (JsonProcessingException impossible) {
            // Not chained: its text could hold a part of the value.
            throw new IllegalStateException("build store " + id + " could not be written as JSON");
        }
    }

    private static Versioned versioned(ResultSet rs) throws SQLException {
        return new Versioned(BuildStoreRows.row(rs), rs.getLong("revision"));
    }

    private static IllegalStateException failed(SQLException e) {
        return new IllegalStateException("failed to read the build stores", e);
    }
}
