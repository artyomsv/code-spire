package dev.codespire.orchestrator.readmodel;

import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
@TestSecurity(user = "TEST-admin", roles = {"spire-viewer", "spire-admin"})
class StandaloneAppendEventTest {

    @Inject
    DataSource pool;

    private final String review = "TEST-review-" + UUID.randomUUID();
    private final List<Connection> borrowed = new ArrayList<>();
    private int attempts;
    private SQLException lastFailure;

    @Test
    void retryReadsTheCompetitorsCommittedMaximumAndKeepsEveryField() throws SQLException {
        ReviewProjection projection = failingInserts(1, "23505");
        EventLine line = new EventLine(review, "TEST-lane", "TEST-reply", "TEST-detail", "TEST-thread", "TEST-comment");

        projection.appendEvent(line);

        assertAttempts(2);
        assertTimeline(1, line);
    }

    @Test
    void fiftiethAttemptCanStillAppendAThreadEvent() throws SQLException {
        ReviewProjection projection = failingInserts(49, "23505");

        projection.appendEvent(review, "TEST-lane", "TEST-reply", null, "TEST-thread");

        assertAttempts(50);
        assertTimeline(49, new EventLine(review, "TEST-lane", "TEST-reply", "", "TEST-thread", null));
    }

    @Test
    void fiftiethCollisionPropagatesTheLastFailure() throws SQLException {
        ReviewProjection projection = failingInserts(50, "23505");

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> projection.appendEvent(review, "TEST-lane", "TEST-posted", "TEST-detail"));

        assertAttempts(50);
        assertNotNull(lastFailure);
        assertSame(lastFailure, failure.getCause());
        assertTimeline(50, null);
    }

    @Test
    void otherIntegrityViolationsFailImmediately() throws SQLException {
        ReviewProjection projection = failingInserts(1, "23502");

        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> projection.appendEvent(review, "TEST-lane", "TEST-posted", "TEST-detail"));

        assertAttempts(1);
        assertNotNull(lastFailure);
        assertSame(lastFailure, failure.getCause());
        assertTimeline(0, null);
    }

    private void assertAttempts(int expected) throws SQLException {
        assertEquals(expected, attempts);
        assertEquals(expected, borrowed.size());
        for (Connection connection : borrowed) {
            assertTrue(connection.isClosed());
        }
    }

    private void assertTimeline(int competitors, EventLine appended) throws SQLException {
        String sql = """
                SELECT seq, review_id, lane, type, detail, thread_ref, comment_id
                FROM review_event WHERE review_id = ? ORDER BY seq
                """;
        try (Connection connection = pool.getConnection();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setString(1, review);
            try (ResultSet rows = statement.executeQuery()) {
                assertRows(rows, competitors, appended);
            }
        }
    }

    private void assertRows(ResultSet rows, int competitors, EventLine appended) throws SQLException {
        for (int seq = 1; seq <= competitors; seq++) {
            assertTrue(rows.next());
            assertEquals(seq, rows.getInt("seq"));
            assertEquals("TEST-competitor", rows.getString("type"));
        }
        if (appended != null) {
            assertTrue(rows.next());
            assertEquals(competitors + 1, rows.getInt("seq"));
            assertEquals(appended, new EventLine(rows.getString("review_id"), rows.getString("lane"),
                    rows.getString("type"), rows.getString("detail"), rows.getString("thread_ref"),
                    rows.getString("comment_id")));
        }
        assertFalse(rows.next());
    }

    private ReviewProjection failingInserts(int failures, String state) {
        ReviewProjection projection = new ReviewProjection();
        projection.dataSource = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{DataSource.class}, (proxy, method, args) -> {
                    Object result = invoke(method, pool, args);
                    return result instanceof Connection connection ? track(connection, failures, state) : result;
                });
        return projection;
    }

    private Connection track(Connection connection, int failures, String state) throws SQLException {
        borrowed.add(connection);
        assertTrue(connection.getAutoCommit());
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                    Object result = invoke(method, connection, args);
                    return result instanceof PreparedStatement statement ? intercept(statement, failures, state) : result;
                });
    }

    private PreparedStatement intercept(PreparedStatement statement, int failures, String state) {
        return (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{PreparedStatement.class}, (proxy, method, args) -> {
                    if ("executeUpdate".equals(method.getName()) && ++attempts <= failures) {
                        failInsert(state);
                    }
                    return invoke(method, statement, args);
                });
    }

    // Commit the winning sequence independently before reporting the loss. The next attempt
    // runs the production INSERT unchanged against the advanced PostgreSQL maximum.
    private void failInsert(String state) throws SQLException {
        if ("23505".equals(state)) {
            insertCompetitor();
        }
        lastFailure = new SQLException("TEST-insert-" + attempts, state);
        throw lastFailure;
    }

    private void insertCompetitor() throws SQLException {
        String sql = """
                INSERT INTO review_event (review_id, seq, lane, type, detail)
                VALUES (?, ?, 'TEST-lane', 'TEST-competitor', 'TEST-detail')
                """;
        try (Connection other = pool.getConnection();
             PreparedStatement statement = other.prepareStatement(sql)) {
            assertTrue(other.getAutoCommit());
            statement.setString(1, review);
            statement.setInt(2, attempts);
            assertEquals(1, statement.executeUpdate());
        }
    }

    private static Object invoke(Method method, Object target, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }
}
