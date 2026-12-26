package dev.codespire.runworker;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.postgresql.ds.PGSimpleDataSource;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The tables of the run worker for a test that runs no application: a database of its own with every migration. */
final class PostgresByHand implements AutoCloseable {
    private static final String IMAGE = "postgres:18.4-alpine";
    private static final String SCHEMA = "runworker";

    private final PostgreSQLContainer database = new PostgreSQLContainer(IMAGE)
            .withDatabaseName("test_workers").withUsername("TEST-workers").withPassword("TEST-workers-only");
    private final PGSimpleDataSource source = new PGSimpleDataSource();

    private PostgresByHand() {
    }

    static PostgresByHand start() {
        PostgresByHand tables = new PostgresByHand();
        tables.database.start();
        try {
            tables.migrate();
            return tables;
        } catch (RuntimeException failure) {
            tables.close();
            throw failure;
        }
    }

    private void migrate() {
        source.setUrl(database.getJdbcUrl());
        source.setUser(database.getUsername());
        source.setPassword(database.getPassword());
        Flyway.configure().dataSource(source).schemas(SCHEMA).defaultSchema(SCHEMA).load().migrate();
        source.setCurrentSchema(SCHEMA);
    }

    DataSource source() {
        return source;
    }

    void change(String sql, Object parameter) throws SQLException {
        try (Connection c = source.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, parameter);
            ps.executeUpdate();
        }
    }

    /** The first column of the first row. */
    String text(String sql, Object parameter) throws SQLException {
        try (Connection c = source.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, parameter);
            try (ResultSet row = ps.executeQuery()) {
                if (!row.next()) {
                    throw new AssertionError("no row for " + parameter);
                }
                return row.getString(1);
            }
        }
    }

    @Override
    public void close() {
        database.stop();
    }
}
