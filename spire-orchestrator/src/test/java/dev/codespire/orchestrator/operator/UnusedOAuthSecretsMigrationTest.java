package dev.codespire.orchestrator.operator;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * V141 on a populated database, in a private schema: the OAuth client secrets nothing reads any more are deleted, and
 * the operator-to-account links, which hold no credential, are kept.
 */
@QuarkusTest
class UnusedOAuthSecretsMigrationTest {

    @Inject
    DataSource dataSource;

    @Test
    void deletesTheSecretsAndKeepsTheLinks() throws SQLException {
        String schema = "test_oauth_secrets_" + UUID.randomUUID().toString().replace("-", "");
        migrate(schema, "140");
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            String previous = c.getSchema();
            try {
                c.setSchema(schema);
                seed(st);
                migrate(schema, "141");
                assertEquals(0, count(st, "scm_oauth_app"));
                assertEquals(0, count(st, "oauth_connect_state"));
                assertEquals(1, count(st, "operator_identity"));
            } finally {
                c.setSchema(previous);
                st.execute("DROP SCHEMA " + schema + " CASCADE");
            }
        }
    }

    private static void seed(Statement st) throws SQLException {
        st.executeUpdate("INSERT INTO scm_oauth_app (provider_type, client_id, client_secret)"
                + " VALUES ('github', 'TEST-client', 'TEST-cipher')");
        st.executeUpdate("INSERT INTO oauth_connect_state (state, oidc_subject, provider_type, redirect_uri)"
                + " VALUES ('TEST-state', 'TEST-SUBJECT', 'github', 'https://TEST-host.example.test/callback')");
        st.executeUpdate("INSERT INTO operator_identity (oidc_subject, provider_type, author_id)"
                + " VALUES ('TEST-SUBJECT', 'github', 'TEST-900001')");
    }

    private static int count(Statement st, String table) throws SQLException {
        try (ResultSet rs = st.executeQuery("SELECT count(*) FROM " + table)) {
            assertTrue(rs.next());
            return rs.getInt(1);
        }
    }

    private void migrate(String schema, String target) {
        Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).target(target).load().migrate();
    }
}
