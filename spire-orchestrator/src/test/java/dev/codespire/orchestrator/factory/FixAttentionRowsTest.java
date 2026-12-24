package dev.codespire.orchestrator.factory;

import dev.codespire.contract.attention.AttentionView;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The panel is evaluated whole, so a fault of the {@code /fix} rows must not take the rows of the others with it. */
class FixAttentionRowsTest {

    private static final AttentionView ANOTHER = new AttentionView("TEST_ROW", AttentionView.Severity.WARNING, null,
            "TEST: a row of another collector", "/settings/general");

    private static Connection connectionThatRefusesTheRead() {
        return (Connection) Proxy.newProxyInstance(Connection.class.getClassLoader(), new Class<?>[] {Connection.class},
                (proxy, method, args) -> {
                    throw new SQLException("TEST: canceling statement due to statement timeout");
                });
    }

    private static List<AttentionView> rowsAfter(FixReadiness readiness) {
        FixAttentionRows fix = new FixAttentionRows();
        fix.readiness = readiness;
        List<AttentionView> rows = new ArrayList<>(List.of(ANOTHER));
        fix.collect(connectionThatRefusesTheRead(), rows);
        return rows;
    }

    @Test
    void aFailedReadOfTheSwitchesKeepsTheOtherRows() {
        assertEquals(List.of(ANOTHER), rowsAfter(new FixReadiness()));
    }

    @Test
    void anyOtherFaultKeepsThemToo() {
        assertEquals(List.of(ANOTHER), rowsAfter(new FixReadiness() {
            @Override
            Sweep sweep() {
                throw new UnsupportedOperationException("TEST: not an IllegalStateException");
            }
        }));
    }
}
