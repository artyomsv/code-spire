package dev.codespire.orchestrator.dashboard;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * One dashboard response is one database snapshot. Its dozen reads run in a single read-only REPEATABLE READ
 * transaction, so a charge committed between two of them is in every panel or in none: the headline, the chart and
 * the tables of one {@code asOf} always add up.
 */
@ApplicationScoped
public class DashboardSnapshot {

    /** Reads on the snapshot's connection. */
    public interface Work<T> {
        T run(Connection connection) throws SQLException;
    }

    @Inject
    DataSource dataSource;

    public <T> T read(Work<T> work) {
        try (Connection connection = dataSource.getConnection()) {
            connection.setAutoCommit(false);
            connection.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
            connection.setReadOnly(true);
            return readAndEnd(connection, work);
        } catch (SQLException e) {
            throw new IllegalStateException("Could not read the dashboard from the database; see the cause", e);
        }
    }

    private static <T> T readAndEnd(Connection connection, Work<T> work) throws SQLException {
        try {
            T result = work.run(connection);
            connection.commit();
            return result;
        } catch (SQLException | RuntimeException e) {
            connection.rollback();
            throw e;
        }
    }
}
