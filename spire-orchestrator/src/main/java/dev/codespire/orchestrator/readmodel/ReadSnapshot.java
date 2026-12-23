package dev.codespire.orchestrator.readmodel;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;

/**
 * Several reads that must agree, on one database snapshot: a single read-only REPEATABLE READ transaction. A charge
 * committed between two reads of the dashboard is in every panel or in none, and a build sent between two reads of a
 * work item is either waiting or sent, never both. {@code now()} is one moment too.
 *
 * <p>Read only from the database here: a call to a forge or a tracker would hold the connection while it waits.
 */
@ApplicationScoped
public class ReadSnapshot {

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
            throw new IllegalStateException("Could not read from the database; see the cause", e);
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
