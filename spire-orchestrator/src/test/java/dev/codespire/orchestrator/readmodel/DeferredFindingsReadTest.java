package dev.codespire.orchestrator.readmodel;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The caller reads the rest of the review in the same transaction, so a failed statement must not end it. */
class DeferredFindingsReadTest {

    private final List<String> calls = new ArrayList<>();

    /** A transaction whose every statement fails, as Postgres answers a query it cannot run. */
    private Connection failing() {
        Savepoint savepoint = (Savepoint) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Savepoint.class},
                (proxy, method, args) -> null);
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> switch (method.getName()) {
                    case "getAutoCommit" -> false;
                    case "setSavepoint" -> savepoint;
                    case "rollback" -> {
                        calls.add("rollback to " + (args != null && args[0] == savepoint ? "savepoint" : "start"));
                        yield null;
                    }
                    case "prepareStatement" -> throw new SQLException("TEST statement failed");
                    default -> throw new UnsupportedOperationException(method.getName());
                });
    }

    @Test
    void aFailedStatementRollsBackToItsSavepointOnly() throws SQLException {
        assertEquals(List.of(), new DeferredFindings().readableOf(failing(), "review::TEST-WS/TEST-deferred#1"));
        assertEquals(List.of("rollback to savepoint"), calls);
    }
}
