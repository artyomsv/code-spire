package dev.codespire.orchestrator.factory;

import dev.codespire.contract.work.AgentInternet;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * What an agent that writes code may open on the internet, per repository (V149). An administrator sets it; nothing in the
 * repository, the ticket or a comment does, because those are what an attacker writes.
 *
 * <p>{@code /fix} and a manual run read it when they are dispatched. A work item's build uses what its preparation was
 * approved with, so a later save cannot open an approved build.
 */
@ApplicationScoped
public class AgentInternetSettings {

    /** The stored word for no setting: the run behaves as its deployment does without one. */
    public static final String INSTALLED = "installed";

    @Inject
    DataSource dataSource;

    /**
     * @param revision 0 when the repository has no row
     * @param setting  null for as installed
     */
    public record Settings(long revision, AgentInternet setting, String updatedBy, Instant updatedAt) {
        static final Settings NONE = new Settings(0, null, null, null);
    }

    /** @param hosts one host an entry; read for the mode {@code hosts} only, blank entries dropped */
    public record Input(long expectedRevision, String mode, List<String> hosts) {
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
            return get(c, repository);
        } catch (SQLException failure) {
            throw database(failure);
        }
    }

    /** On the caller's connection, so a registration reads it in the transaction that checked the build setup. */
    public Settings get(Connection c, UUID repository) throws SQLException {
        return read(c, repository, SELECT);
    }

    private static final String SELECT =
            "SELECT revision, mode, hosts, updated_by, updated_at FROM repository_agent_internet WHERE repository_id = ?";

    private static Settings read(Connection c, UUID repository, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, repository);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Settings.NONE;
                }
                AgentInternet setting = settingOf(rs.getString(2), List.of((String[]) rs.getArray(3).getArray()));
                return new Settings(rs.getLong(1), setting, rs.getString(4), rs.getTimestamp(5).toInstant());
            }
        }
    }

    /** The stored and sent word. */
    static String wire(AgentInternet setting) {
        return setting == null ? INSTALLED : setting.mode().name().toLowerCase(Locale.ROOT);
    }

    /** The setting of a stored or sent word; null for as installed. */
    static AgentInternet settingOf(String mode, List<String> hosts) {
        for (AgentInternet.Mode known : AgentInternet.Mode.values()) {
            if (known.name().toLowerCase(Locale.ROOT).equals(mode)) {
                return new AgentInternet(known, known == AgentInternet.Mode.HOSTS ? hosts : List.of());
            }
        }
        if (INSTALLED.equals(mode)) {
            return null;
        }
        throw new Refused("agent_internet_invalid");
    }

    private static AgentInternet checked(Input input) {
        List<String> hosts = input.hosts() == null ? List.of()
                : input.hosts().stream().filter(host -> host != null && !host.isBlank()).toList();
        if (AgentInternet.Mode.HOSTS.name().toLowerCase(Locale.ROOT).equals(input.mode())) {
            if (hosts.isEmpty()) {
                throw new Refused("agent_internet_hosts_empty");
            }
            if (hosts.size() > AgentInternet.MAX_HOSTS) {
                throw new Refused("agent_internet_hosts_too_many");
            }
            if (!hosts.stream().allMatch(AgentInternet::validHost)) {
                throw new Refused("agent_internet_host_invalid");
            }
        }
        return settingOf(input.mode(), hosts);
    }

    /**
     * Saves, and counts the save as a change of the build setup when there is one: a specification or plan the factory is
     * writing, or wrote and waits for an answer, was shown with the old setting, and the setup's revision is what refuses it.
     * A task copied from its ticket binds the setting it was prepared with, shows it, and keeps it until prepared again.
     */
    @Transactional
    public Settings save(UUID repository, Input input, String subject) {
        if (input == null) {
            throw new Refused("agent_internet_required");
        }
        if (subject == null || subject.isBlank()) {
            throw new Refused("operator_identity_required");
        }
        AgentInternet setting = checked(input);
        try (Connection c = dataSource.getConnection()) {
            // The repository row first, the same lock order as the build setup, the land setup and the policy save.
            if (!lockRepository(c, repository)) {
                throw new Refused("repository_unknown");
            }
            if (read(c, repository, SELECT + " FOR UPDATE").revision() != input.expectedRevision()) {
                throw new Refused("agent_internet_changed");
            }
            write(c, repository, new Settings(0, setting, subject, null));
            return get(c, repository);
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

    private static void write(Connection c, UUID repository, Settings saved) throws SQLException {
        AgentInternet setting = saved.setting();
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO repository_agent_internet(repository_id, mode, hosts, updated_by) VALUES (?, ?, ?, ?)
                ON CONFLICT (repository_id) DO UPDATE SET mode = excluded.mode, hosts = excluded.hosts,
                    updated_by = excluded.updated_by, updated_at = now(),
                    revision = repository_agent_internet.revision + 1
                """)) {
            ps.setObject(1, repository);
            ps.setString(2, wire(setting));
            ps.setArray(3, c.createArrayOf("text", setting == null ? new String[0] : setting.hosts().toArray()));
            ps.setString(4, saved.updatedBy());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = c.prepareStatement(
                "UPDATE repository_build_defaults SET revision = revision + 1 WHERE repository_id = ?")) {
            ps.setObject(1, repository);
            ps.executeUpdate();
        }
    }

    private static IllegalStateException database(SQLException failure) {
        return new IllegalStateException("The repository's agent internet setting could not be read or saved", failure);
    }
}
