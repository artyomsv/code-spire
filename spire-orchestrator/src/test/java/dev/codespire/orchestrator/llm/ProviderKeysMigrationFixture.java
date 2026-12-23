package dev.codespire.orchestrator.llm;

import jakarta.inject.Inject;
import org.flywaydb.core.Flyway;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

/** V159 in a private schema: migrate to V158, seed, migrate to V159, check. */
abstract class ProviderKeysMigrationFixture {

    @Inject DataSource dataSource;

    interface Step {
        void run(Connection c) throws SQLException;
    }

    void inStagedSchema(Step seed, Step check) throws SQLException {
        String schema = "test_provider_keys_" + UUID.randomUUID().toString().replace("-", "");
        migrate(schema, "158");
        try (Connection c = dataSource.getConnection()) {
            String previous = c.getSchema();
            try {
                c.setSchema(schema);
                seed.run(c);
                migrate(schema, "159");
                check.run(c);
            } finally {
                c.setSchema(previous);
                try (Statement st = c.createStatement()) {
                    st.execute("DROP SCHEMA " + schema + " CASCADE");
                }
            }
        }
    }

    void migrate(String schema, String target) {
        Flyway.configure().dataSource(dataSource).schemas(schema).defaultSchema(schema).target(target).load().migrate();
    }

    static String one(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement(); ResultSet rs = st.executeQuery(sql)) {
            return rs.next() ? rs.getString(1) : null;
        }
    }

    static void run(Connection c, String sql) throws SQLException {
        try (Statement st = c.createStatement()) {
            st.execute(sql);
        }
    }
}
