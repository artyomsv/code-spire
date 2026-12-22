package dev.codespire.orchestrator.factory;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/** Clears the way for a suite that deletes every LLM provider: the schema keeps a provider while a live key names it. */
public final class TestPoolKeys {

    private TestPoolKeys() {
    }

    /** Erases every API key, as the pool does for a used one: another suite's runs still point at the rows. */
    public static void eraseAll(DataSource dataSource) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                UPDATE harness_credential SET api_key = NULL, account_ref = NULL, enabled = FALSE, erased_at = now()
                 WHERE auth_mode = 'API_KEY' AND erased_at IS NULL
                """)) {
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("could not erase the API keys", e);
        }
    }
}
