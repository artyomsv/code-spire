package dev.codespire.orchestrator.factory;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Whether {@code /fix} may start a run on a repository (V169, artyomsv/code-spire#625). An administrator sets it; what a
 * fix runs with is the repository's build setup ({@link BuildDefaults}), so there is one place to choose it.
 */
@ApplicationScoped
public class FixSettings {

    @Inject
    DataSource dataSource;

    /** @param revision 0 when the repository has no row, which is off */
    public record Settings(long revision, boolean enabled, String updatedBy, Instant updatedAt) {
        static final Settings NONE = new Settings(0, false, null, null);
    }

    /** @param enabled a wrapper, so a request that leaves it out is refused rather than read as off */
    public record Input(long expectedRevision, Boolean enabled) {
    }

    /** A repository in use whose switch is on. */
    public record SwitchedOn(UUID repository, String fullName) {
    }

    /** A refusal that names its rule, so the screen can say what to change rather than "400". */
    public static final class Refused extends RuntimeException {
        private final String reason;

        Refused(String reason) {
            super(reason);
            this.reason = reason;
        }

        public String reason() {
            return reason;
        }
    }

    public Settings get(UUID repository) {
        try (Connection c = dataSource.getConnection()) {
            return read(c, repository, SELECT);
        } catch (SQLException failure) {
            throw database(failure);
        }
    }

    /** The enabled repositories with the switch on, on the attention panel's connection. */
    public static List<SwitchedOn> switchedOn(Connection c) throws SQLException {
        List<SwitchedOn> found = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT r.id, r.workspace || '/' || r.slug AS name
                  FROM repository_fix_settings f JOIN repository r ON r.id = f.repository_id
                 WHERE f.enabled AND r.enabled ORDER BY name, r.id
                """); ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                found.add(new SwitchedOn(rs.getObject(1, UUID.class), rs.getString(2)));
            }
        }
        return found;
    }

    private static final String SELECT =
            "SELECT revision, enabled, updated_by, updated_at FROM repository_fix_settings WHERE repository_id = ?";

    private static Settings read(Connection c, UUID repository, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, repository);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Settings(rs.getLong(1), rs.getBoolean(2), rs.getString(3),
                        rs.getTimestamp(4).toInstant()) : Settings.NONE;
            }
        }
    }

    @Transactional
    public Settings save(UUID repository, Input input, String subject) {
        if (input == null) {
            throw new Refused("fix_settings_required");
        }
        if (subject == null || subject.isBlank()) {
            throw new Refused("operator_identity_required");
        }
        if (input.enabled() == null) {
            throw new Refused("fix_setting_invalid");
        }
        try (Connection c = dataSource.getConnection()) {
            // The repository row first, the same lock order as the build setup, the internet setting and the land setup.
            if (!lockRepository(c, repository)) {
                throw new Refused("repository_unknown");
            }
            if (read(c, repository, SELECT + " FOR UPDATE").revision() != input.expectedRevision()) {
                throw new Refused("fix_settings_changed");
            }
            write(c, repository, input.enabled(), subject);
            return read(c, repository, SELECT);
        } catch (SQLException failure) {
            throw database(failure);
        }
    }

    private static boolean lockRepository(Connection c, UUID repository) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT id FROM repository WHERE id = ? FOR UPDATE")) {
            ps.setObject(1, repository);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private static void write(Connection c, UUID repository, boolean enabled, String subject) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO repository_fix_settings(repository_id, enabled, updated_by) VALUES (?, ?, ?)
                ON CONFLICT (repository_id) DO UPDATE SET enabled = excluded.enabled, updated_by = excluded.updated_by,
                    updated_at = now(), revision = repository_fix_settings.revision + 1
                """)) {
            ps.setObject(1, repository);
            ps.setBoolean(2, enabled);
            ps.setString(3, subject);
            ps.executeUpdate();
        }
    }

    private static IllegalStateException database(SQLException failure) {
        return new IllegalStateException("The repository's /fix setting could not be read or saved", failure);
    }
}
