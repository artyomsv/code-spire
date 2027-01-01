package dev.codespire.orchestrator.imageregistry;

import dev.codespire.imagestore.RegistryAddress;
import dev.codespire.secrets.WithoutText;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** The SQL of {@code image_registry}. No failure keeps the text of the database: it can quote the address of a row. */
@ApplicationScoped
class ImageRegistryRows {

    private static final long WRITE_LOCK = 0x494D_4147_4552_4547L;

    private static final String SELECT =
            "SELECT id, host, path_prefix, username, secret, selected, revision FROM image_registry";

    @Inject
    DataSource dataSource;

    /**
     * One registry, with its secret still encrypted. The address is only text here, so a row with one that is no longer
     * accepted can still be listed, repaired and deleted.
     */
    record RegistryRow(UUID id, String host, String pathPrefix, String username, String sealedSecret, boolean selected,
                       long revision) {

        /** In the form of today: an earlier version saved Docker Hub with its port too, and the row still has it. */
        boolean isAt(RegistryAddress address) {
            try {
                return RegistryAddress.of(host, pathPrefix).equals(address);
            } catch (IllegalArgumentException notAccepted) {
                return false;
            }
        }

        @Override
        public String toString() {
            return "RegistryRow[id=" + id + ", revision=" + revision + "]";
        }
    }

    /**
     * Holds up every other change until the transaction ends. Rows alone cannot: two people who add the first registry at
     * once would both find an empty table, and both would select theirs.
     */
    void lockForChange() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT pg_advisory_xact_lock(?)")) {
            ps.setLong(1, WRITE_LOCK);
            ps.executeQuery().close();
        } catch (SQLException e) {
            throw failed("lock the image registries", e);
        }
    }

    List<RegistryRow> all() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(SELECT + " ORDER BY host, path_prefix");
             ResultSet rs = ps.executeQuery()) {
            List<RegistryRow> rows = new ArrayList<>();
            while (rs.next()) {
                rows.add(row(rs));
            }
            return List.copyOf(rows);
        } catch (SQLException e) {
            throw failed("read the image registries", e);
        }
    }

    Optional<RegistryRow> selected(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SELECT + " WHERE selected"); ResultSet rs = ps.executeQuery()) {
            return rs.next() ? Optional.of(row(rs)) : Optional.empty();
        }
    }

    boolean hasSelected() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT 1 FROM image_registry WHERE selected");
             ResultSet rs = ps.executeQuery()) {
            return rs.next();
        } catch (SQLException e) {
            throw failed("read the selected image registry", e);
        }
    }

    void insert(RegistryRow row, String actor) {
        String sql = "INSERT INTO image_registry (host, path_prefix, username, secret, updated_by, id, selected)"
                + " VALUES (?, ?, ?, ?, ?, ?, ?)";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            bindSaved(ps, row, actor);
            ps.setBoolean(7, row.selected());
            ps.executeUpdate();
        } catch (SQLException e) {
            throw failed("add an image registry", e);
        }
    }

    /**
     * @param row with the revision that it replaces
     * @return false when the row has another revision, and then nothing was changed
     */
    boolean update(RegistryRow row, String actor) {
        String sql = "UPDATE image_registry SET host = ?, path_prefix = ?, username = ?, secret = ?, updated_by = ?,"
                + " revision = revision + 1, updated_at = now() WHERE id = ? AND revision = ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            bindSaved(ps, row, actor);
            ps.setLong(7, row.revision());
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw failed("change an image registry", e);
        }
    }

    private static void bindSaved(PreparedStatement ps, RegistryRow row, String actor) throws SQLException {
        ps.setString(1, row.host());
        ps.setString(2, row.pathPrefix());
        ps.setString(3, row.username());
        ps.setString(4, row.sealedSecret());
        ps.setString(5, actor);
        ps.setObject(6, row.id());
    }

    /** Two statements, because the index allows no moment with two selected rows. */
    void select(UUID id, String actor) {
        try (Connection c = dataSource.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement(
                    "UPDATE image_registry SET selected = FALSE WHERE selected AND id <> ?")) {
                ps.setObject(1, id);
                ps.executeUpdate();
            }
            try (PreparedStatement ps = c.prepareStatement("UPDATE image_registry SET selected = TRUE, updated_by = ?,"
                    + " updated_at = now() WHERE id = ? AND NOT selected")) {
                ps.setString(1, actor);
                ps.setObject(2, id);
                ps.executeUpdate();
            }
        } catch (SQLException e) {
            throw failed("select an image registry", e);
        }
    }

    /** @return false when the row has another revision, and then nothing was deleted */
    boolean delete(UUID id, long revision) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("DELETE FROM image_registry WHERE id = ? AND revision = ?")) {
            ps.setObject(1, id);
            ps.setLong(2, revision);
            return ps.executeUpdate() == 1;
        } catch (SQLException e) {
            throw failed("delete an image registry", e);
        }
    }

    private static RegistryRow row(ResultSet rs) throws SQLException {
        return new RegistryRow(rs.getObject("id", UUID.class), rs.getString("host"), rs.getString("path_prefix"),
                rs.getString("username"), rs.getString("secret"), rs.getBoolean("selected"), rs.getLong("revision"));
    }

    private static IllegalStateException failed(String what, SQLException e) {
        return new IllegalStateException("failed to " + what, WithoutText.of(e));
    }
}
