package dev.codespire.orchestrator.readmodel;

import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class TransactionalAppendEventTest {
    @Inject DataSource pool;

    private int borrows;
    private int attempts;
    private SQLException insertFailure;

    @Test
    void fiftyZeroCountsExhaustTheEnlistedWriter() {
        SQLException failure = appendExpectingFailure();
        assertEquals(50, attempts);
        assertEquals("Could not allocate a review_event sequence for TEST-review after 50 attempts",
                failure.getMessage());
    }

    @ParameterizedTest
    @ValueSource(strings = {"23505", "23502"})
    void unrelatedUniqueAndNotNullViolationsEscapeImmediately(String state) {
        insertFailure = new SQLException("TEST unrelated constraint", state);
        assertSame(insertFailure, appendExpectingFailure());
        assertEquals(1, attempts);
    }

    private SQLException appendExpectingFailure() {
        ReviewProjection projection = new ReviewProjection();
        projection.dataSource = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{DataSource.class}, (proxy, method, args) -> {
                    Object result = invoke(method, pool, args);
                    if (!(result instanceof Connection connection)) return result;
                    borrows++;
                    assertTrue(QuarkusTransaction.isActive());
                    assertFalse(connection.getAutoCommit());
                    return track(connection);
                });
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> QuarkusTransaction.requiringNew().run(() ->
                        projection.appendEvent("TEST-review", "TEST-lane", "TEST-event", "TEST-detail")));
        assertEquals(1, borrows);
        return assertInstanceOf(SQLException.class, failure.getCause());
    }

    private Connection track(Connection connection) {
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                    Object result = invoke(method, connection, args);
                    if (!(result instanceof PreparedStatement statement)) return result;
                    assertTrue(args[0].toString().contains("ON CONFLICT ON CONSTRAINT uq_review_event_seq DO NOTHING"));
                    return intercept(statement);
                });
    }

    // Keep Agroal enlistment, statement preparation and binding real. Control only the insert result.
    private PreparedStatement intercept(PreparedStatement statement) {
        return (PreparedStatement) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{PreparedStatement.class}, (proxy, method, args) -> {
                    if (!"executeUpdate".equals(method.getName())) return invoke(method, statement, args);
                    assertTrue(++attempts <= 50, "unexpected extra timeline attempt");
                    if (insertFailure != null) throw insertFailure;
                    return 0;
                });
    }

    private static Object invoke(Method method, Object target, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }
}
