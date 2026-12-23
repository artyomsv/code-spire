package dev.codespire.orchestrator.buildstore;

import dev.codespire.objectstore.StoreLocation;
import dev.codespire.orchestrator.buildstore.BuildStoreCipher.SealedKeys;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The SQL of {@code build_store} and {@code build_store_selection}. */
@ApplicationScoped
class BuildStoreRows {

    /** The columns of {@link #row}. */
    static final String STORE =
            "s.id, s.endpoint, s.region, s.bucket, s.path_prefix, s.path_style, s.access_key_enc, s.secret_key_enc";

    @Inject
    DataSource dataSource;

    /** One place, with its keys still encrypted. */
    record StoreRow(UUID id, StoreLocation location, SealedKeys keys) {
    }

    /**
     * The whole setting, from one statement, so its parts belong together.
     *
     * @param selectedId null when disk is selected
     * @param places     every place that was ever saved and not deleted, the selected one too
     */
    record Setting(int revision, UUID selectedId, List<StoreRow> places) {

        /** The selected place, or empty for disk. */
        Optional<StoreRow> selected() {
            return places.stream().filter(place -> place.id().equals(selectedId)).findFirst();
        }

        /** The places that were selected before. */
        List<StoreRow> earlier() {
            return places.stream().filter(place -> !place.id().equals(selectedId)).toList();
        }

        /** The row of this address, bucket and path, selected or not. */
        Optional<StoreRow> at(StoreLocation location) {
            return places.stream().filter(place -> place.location().isSameBucket(location)
                    && place.location().pathPrefix().equals(location.pathPrefix())).findFirst();
        }
    }

    Setting setting() {
        String sql = "SELECT " + STORE + ", c.revision AS setting_revision, c.selected_id"
                + " FROM build_store_selection c LEFT JOIN build_store s ON s.deleted_at IS NULL ORDER BY s.created_at, s.id";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            requireRow(rs);
            int revision = rs.getInt("setting_revision");
            UUID selectedId = rs.getObject("selected_id", UUID.class);
            return new Setting(revision, selectedId, places(rs));
        } catch (SQLException e) {
            throw new IllegalStateException("failed to read the build storage setting", e);
        }
    }

    /** Holds the setting until the transaction ends, so two saves cannot both pass the check of the revision. */
    int lockRevision() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT revision FROM build_store_selection FOR UPDATE");
             ResultSet rs = ps.executeQuery()) {
            requireRow(rs);
            return rs.getInt(1);
        } catch (SQLException e) {
            throw new IllegalStateException("failed to lock the build storage setting", e);
        }
    }

    void insert(StoreRow store) {
        String sql = "INSERT INTO build_store (region, path_style, access_key_enc, secret_key_enc, id, endpoint, bucket,"
                + " path_prefix) VALUES (?, ?, ?, ?, ?, ?, ?, ?)";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            bindChangeable(ps, store);
            ps.setString(6, store.location().endpoint());
            ps.setString(7, store.location().bucket());
            ps.setString(8, store.location().pathPrefix());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("failed to add a build store", e);
        }
    }

    /** Saves what may change without making it another place, and brings the row back when it was retired. */
    void update(StoreRow store) {
        String sql = "UPDATE build_store SET region = ?, path_style = ?, access_key_enc = ?, secret_key_enc = ?,"
                + " revision = revision + 1, updated_at = now(), retired_at = NULL WHERE id = ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            bindChangeable(ps, store);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("failed to change a build store", e);
        }
    }

    private static void bindChangeable(PreparedStatement ps, StoreRow store) throws SQLException {
        ps.setString(1, store.location().region());
        ps.setBoolean(2, store.location().pathStyle());
        ps.setString(3, store.keys().accessKey());
        ps.setString(4, store.keys().secretKey());
        ps.setObject(5, store.id());
    }

    /** For a change that selects nothing: a page that was read before it is refused. */
    void raiseRevision() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("UPDATE build_store_selection SET revision = revision + 1")) {
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("failed to raise the revision of the build storage setting", e);
        }
    }

    /** Selects a place, or disk for null, raises the setting's revision, and retires the place that was selected. */
    void select(UUID id) {
        try (Connection c = dataSource.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("UPDATE build_store SET retired_at = now(), updated_at = now()"
                    + " WHERE retired_at IS NULL AND id IS DISTINCT FROM ?")) {
                ps.setObject(1, id, Types.OTHER);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE build_store_selection SET selected_id = ?, revision = revision + 1")) {
                ps.setObject(1, id, Types.OTHER);
                ps.executeUpdate();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("failed to select a build store", e);
        }
    }

    /** All rows from the current one on. Before the first save there is one row without a place. */
    private static List<StoreRow> places(ResultSet rs) throws SQLException {
        List<StoreRow> places = new ArrayList<>();
        do {
            if (rs.getObject("id") != null) {
                places.add(row(rs));
            }
        } while (rs.next());
        return List.copyOf(places);
    }

    /** Deletes the keys of a place and keeps its row, whose id every run worker is told. */
    void delete(UUID id) {
        String sql = "UPDATE build_store SET deleted_at = now(), updated_at = now(), access_key_enc = NULL,"
                + " secret_key_enc = NULL WHERE id = ? AND deleted_at IS NULL";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, id);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("failed to delete a build store", e);
        }
    }

    /** Waits for every dispatch that names this place, and holds up the next one. @return whether the place exists */
    boolean lock(UUID id) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT id FROM build_store WHERE id = ? AND deleted_at IS NULL FOR UPDATE")) {
            ps.setObject(1, id);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("failed to lock a build store", e);
        }
    }

    static StoreRow row(ResultSet rs) throws SQLException {
        StoreLocation location = new StoreLocation(rs.getString("endpoint"), rs.getString("region"),
                rs.getString("bucket"), rs.getString("path_prefix"), rs.getBoolean("path_style"));
        return new StoreRow(rs.getObject("id", UUID.class), location,
                new SealedKeys(rs.getString("access_key_enc"), rs.getString("secret_key_enc")));
    }

    private static void requireRow(ResultSet rs) throws SQLException {
        if (!rs.next()) {
            throw new IllegalStateException("build_store_selection has no row");
        }
    }
}
