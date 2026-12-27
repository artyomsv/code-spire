package dev.codespire.orchestrator.factory;

import dev.codespire.contract.scm.ForgeOrigin;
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

/**
 * Reads the {@link FixSetup} of a repository.
 *
 * <p><b>One statement, so one snapshot.</b> With the switch and the build setup read one after the other, a dispatch could
 * see the switch while it was on and a payment that was saved after it was turned off: a paid run nobody allowed.
 */
@ApplicationScoped
public class FixSetups {

    private static final String SELECT = """
            SELECT r.id AS repository, r.workspace || '/' || r.slug AS name, r.scm_type, r.forge_origin, r.enabled AS in_use,
                   COALESCE(f.enabled, FALSE) AS switched_on, i.mode AS internet_mode, i.hosts AS internet_hosts,
                   factory.id AS factory_id, factory.base_url AS factory_url, factory.bot_username AS factory_login,
                   factory.bot_account_id AS factory_identity,
                   factory.enabled AND factory.role = 'FACTORY' AND factory.type = r.scm_type AS factory_fits,
                   reviewer.id AS reviewer_id, reviewer.base_url AS reviewer_url, reviewer.bot_username AS reviewer_login,
                   reviewer.bot_account_id AS reviewer_identity,
                   reviewer.enabled AND reviewer.role = 'REVIEWER' AND reviewer.type = r.scm_type AS reviewer_fits,
                   d.*
              FROM repository r
              LEFT JOIN repository_fix_settings f ON f.repository_id = r.id
              LEFT JOIN repository_build_defaults d ON d.repository_id = r.id
              LEFT JOIN repository_agent_internet i ON i.repository_id = r.id
              LEFT JOIN repository_account fa ON fa.repository_id = r.id AND fa.role = 'FACTORY'
              LEFT JOIN scm_provider factory ON factory.id = fa.account_id
              LEFT JOIN repository_account ra ON ra.repository_id = r.id AND ra.role = 'REVIEWER'
              LEFT JOIN scm_provider reviewer ON reviewer.id = ra.account_id
            """;

    @Inject
    DataSource dataSource;

    /** Empty when the repository is not registered. */
    public Optional<FixSetup> find(UUID repository) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement(SELECT + " WHERE r.id = ?")) {
            ps.setObject(1, repository);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(read(rs)) : Optional.empty();
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("What a /fix on repository " + repository + " runs with could not be read", failure);
        }
    }

    /** The repositories in use with the switch on, in one read on the attention panel's connection. */
    static List<FixSetup> switchedOn(Connection c) throws SQLException {
        List<FixSetup> found = new ArrayList<>();
        try (PreparedStatement ps = c.prepareStatement(SELECT + " WHERE f.enabled AND r.enabled ORDER BY name, r.id");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                found.add(read(rs));
            }
        }
        return found;
    }

    private static FixSetup read(ResultSet rs) throws SQLException {
        FixSetup.Repository repository = new FixSetup.Repository(rs.getObject("repository", UUID.class), rs.getString("name"),
                rs.getString("scm_type"), rs.getString("forge_origin"), rs.getBoolean("in_use"));
        String mode = rs.getString("internet_mode");
        return new FixSetup(repository, rs.getBoolean("switched_on"), BuildDefaults.read(rs),
                mode == null ? null : AgentInternetSettings.settingOf(mode, List.of((String[]) rs.getArray("internet_hosts").getArray())),
                account(rs, "factory"), account(rs, "reviewer"));
    }

    private static FixSetup.Account account(ResultSet rs, String role) throws SQLException {
        if (rs.getObject(role + "_id") == null) {
            return null;
        }
        boolean usable = rs.getBoolean(role + "_fits") && isOn(rs.getString(role + "_url"), rs.getString("forge_origin"));
        return new FixSetup.Account(usable, rs.getString(role + "_login"), rs.getString(role + "_identity"));
    }

    /** An address nobody can read is on no forge. Thrown, it would hide every other fact of the repository. */
    private static boolean isOn(String baseUrl, String forgeOrigin) {
        try {
            return ForgeOrigin.of(baseUrl).equals(forgeOrigin);
        } catch (IllegalArgumentException unreadable) {
            return false;
        }
    }
}
