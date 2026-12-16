package dev.codespire.orchestrator.operator;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/**
 * Who has signed in, so a screen can show a name beside a recorded subject instead of an opaque id.
 *
 * <p>Recorded from the session the dashboard already establishes. Deliberately not a directory of
 * everyone the identity provider knows: this deployment has no right to enumerate that and no way
 * to keep it current.
 *
 * <p>A row grants nothing. Authorization is the token's roles on every request, exactly as before —
 * this table is a display convenience, and treating it as anything more would be a second, stale
 * source of truth about who may do what.
 */
@ApplicationScoped
public class OperatorDirectory {

    /** {@code subject} is the stable OIDC id; {@code username} is mutable and shown, never keyed on. */
    public record Operator(String subject, String username, String displayName) {
    }

    private static final org.jboss.logging.Logger LOG =
            org.jboss.logging.Logger.getLogger(OperatorDirectory.class);

    @Inject
    DataSource dataSource;

    /**
     * Records that this operator was here.
     *
     * <p>Never throws. It runs on the session probe every screen calls, and a dashboard that refuses
     * to load because a convenience table could not be written would be a worse outcome than
     * one name shown as its subject.
     */
    @Transactional
    public void seen(String subject, String username, String displayName) {
        if (subject == null || subject.isBlank()) {
            return;
        }
        String sql = """
                INSERT INTO operator_seen (oidc_subject, username, display_name)
                VALUES (?, ?, ?)
                ON CONFLICT (oidc_subject) DO UPDATE SET
                    username = EXCLUDED.username,
                    display_name = EXCLUDED.display_name,
                    last_seen_at = now()
                """;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, subject);
            ps.setString(2, username == null ? "" : username);
            ps.setString(3, displayName == null ? "" : displayName);
            ps.executeUpdate();
        } catch (SQLException e) {
            LOG.warn("could not record the signed-in operator", e);
        }
    }

    /**
     * The newest release this operator has seen in the dashboard's changelog, or empty when none is
     * recorded (no row, no marker yet, or a blank subject).
     *
     * <p>Never throws: it is read on the session probe, and a dashboard that cannot load its session
     * over a display marker is the worse outcome. A failed read answers empty, which shows nothing.
     */
    public String changelogSeen(String subject) {
        if (subject == null || subject.isBlank()) {
            return "";
        }
        String sql = "SELECT changelog_seen_version FROM operator_seen WHERE oidc_subject = ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, subject);
            try (ResultSet rs = ps.executeQuery()) {
                String version = rs.next() ? rs.getString(1) : null;
                return version == null ? "" : version;
            }
        } catch (SQLException e) {
            LOG.warn("could not read the operator's last seen changelog version", e);
            return "";
        }
    }

    /**
     * Records that this operator has seen {@code version}, unless a newer one is already recorded.
     *
     * <p>Two tabs, or a tab opened before an upgrade, may send an older version after a newer one; the
     * row is locked for the comparison so the higher one always stays. No row (a subject never
     * recorded, such as one that is an email address) stores nothing.
     */
    @Transactional
    public void markChangelogSeen(String subject, ReleaseVersion version) {
        if (subject == null || subject.isBlank()) {
            return;
        }
        String read = "SELECT changelog_seen_version FROM operator_seen WHERE oidc_subject = ? FOR UPDATE";
        String write = "UPDATE operator_seen SET changelog_seen_version = ? WHERE oidc_subject = ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(read)) {
            ps.setString(1, subject);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next() || !isNewer(version, rs.getString(1))) {
                    return;
                }
            }
            try (PreparedStatement update = c.prepareStatement(write)) {
                update.setString(1, version.toString());
                update.setString(2, subject);
                update.executeUpdate();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("could not record the operator's last seen changelog version", e);
        }
    }

    private static boolean isNewer(ReleaseVersion version, String stored) {
        return ReleaseVersion.parse(stored).map(current -> version.compareTo(current) > 0).orElse(true);
    }

    /**
     * The operators among {@code subjects} who have signed in here, for showing a name beside a recorded subject. A
     * subject never seen here is simply absent; the caller shows the subject.
     */
    public List<Operator> named(java.util.Collection<String> subjects) {
        if (subjects.isEmpty()) {
            return List.of();
        }
        String sql = "SELECT oidc_subject, username, display_name FROM operator_seen WHERE oidc_subject = ANY(?)";
        List<Operator> out = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setArray(1, c.createArrayOf("varchar", subjects.toArray()));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.add(new Operator(rs.getString("oidc_subject"), rs.getString("username"), rs.getString("display_name")));
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read the operators " + subjects.size() + " recorded subjects name", e);
        }
        return out;
    }
}
