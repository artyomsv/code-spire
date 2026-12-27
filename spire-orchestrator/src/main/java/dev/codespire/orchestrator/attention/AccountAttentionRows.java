package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.attention.AttentionView.Severity;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ProviderRole;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/** The accounts of source control and context: none configured, no bot identity, a missing scope, a source without one. */
final class AccountAttentionRows {

    private AccountAttentionRows() {
    }

    static void collect(Connection c, List<AttentionView> rows) throws SQLException {
        scmProviderRows(c, rows);
        accountScopeRows(c, rows);
        contextMigrationRows(c, rows);
    }

    private static void accountScopeRows(Connection c, List<AttentionView> rows) throws SQLException {
        try (var ps = c.prepareStatement("SELECT id, name, type, role, reported_scopes, scopes_checked_at FROM scm_provider "
                + "WHERE enabled = TRUE AND reported_scopes IS NOT NULL"); var rs = ps.executeQuery()) {
            while (rs.next()) {
                if (ProviderClients.scopesNeedAttention(rs.getString("type"),
                        ProviderRole.valueOf(rs.getString("role")), rs.getString("reported_scopes"))) {
                    rows.add(new AttentionView("ACCOUNT_SCOPE_ADVICE", Severity.WARNING, rs.getString("name"),
                            "The token's reported scopes do not include the expected "
                                    + ("FACTORY".equals(rs.getString("role")) ? "write" : "read")
                                    + " scope. Check the account's permissions; reported scopes alone cannot establish access.",
                            AttentionQueries.editLink("/settings/accounts", rs.getObject("id", UUID.class)))
                            .withSince(StoredTime.of(rs, "scopes_checked_at")));
                }
            }
        }
    }

    private static void contextMigrationRows(Connection c, List<AttentionView> rows) throws SQLException {
        // Disabled sources also need recovery before a later release removes the legacy columns.
        try (var ps = c.prepareStatement("SELECT id, name FROM context_provider WHERE account_id IS NULL");
             var rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(new AttentionView("CONTEXT_ACCOUNT_MIGRATION_REQUIRED", Severity.WARNING, rs.getString("name"),
                        "This source still holds a legacy credential and cannot resolve. Select a compatible account to restore it.",
                        AttentionQueries.editLink("/settings/context", rs.getObject("id", UUID.class))));
            }
        }
    }

    private static void scmProviderRows(Connection c, List<AttentionView> rows) throws SQLException {
        // role = 'REVIEWER' on both queries: since V44 a workspace may also hold a FACTORY row, which
        // reviews nothing. Counting it here said "source control is configured" for a deployment
        // that could review no pull request, and warned about a push identity that holds no
        // conversation.
        if (count(c, "SELECT COUNT(*) FROM scm_provider WHERE enabled = TRUE AND role = 'REVIEWER'") == 0) {
            rows.add(new AttentionView("SCM_PROVIDER_MISSING", Severity.BLOCKING, null,
                    "No enabled source-control provider is configured, so no pull request can be reviewed.",
                    "/settings/accounts"));
        }
        // bot_account_id is NOT NULL DEFAULT '' while bot_username is a nullable TEXT, so both
        // blank forms have to be tested. Either field alone is enough to identify the bot.
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT id, name FROM scm_provider
                 WHERE enabled = TRUE
                   AND role = 'REVIEWER'
                   AND (bot_account_id IS NULL OR bot_account_id = '')
                   AND (bot_username   IS NULL OR bot_username   = '')
                 ORDER BY name
                """);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                rows.add(new AttentionView("BOT_IDENTITY_UNRESOLVED", Severity.WARNING, rs.getString("name"),
                        "The bot's own identity could not be resolved, so it cannot recognise its own "
                                + "comments and will not hold a conversation.",
                        AttentionQueries.editLink("/settings/accounts", rs.getObject("id", UUID.class))));
            }
        }
    }

    private static int count(Connection c, String sql) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql); ResultSet rs = ps.executeQuery()) {
            return rs.next() ? rs.getInt(1) : 0;
        }
    }
}
