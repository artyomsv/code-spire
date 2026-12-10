package dev.codespire.orchestrator.caps;

import dev.codespire.contract.review.TokenType;
import dev.codespire.orchestrator.llm.CallRefs;
import dev.codespire.orchestrator.llm.ChargeCall;
import dev.codespire.orchestrator.llm.ChargeKind;
import dev.codespire.orchestrator.llm.ChargeLine;
import dev.codespire.orchestrator.llm.RunSpend;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The seat exclusion fails toward enforcement (review of PR #482, security/H-1). It reads {@code harness_credential},
 * which the cap read did not before; if only that relation is unreadable, the read must fall back to counting every
 * charge rather than report an unreadable ledger, which the gate turns into ALLOW for API-paid work.
 *
 * <p>The ledger here is the real one; only a statement that names {@code harness_credential} is refused, as a missing
 * grant on that one relation would refuse it. Deltas against a baseline, as in {@link SpendWindowIT}.
 */
@QuarkusTest
class SpendWindowSeatFallbackIT {

    private static final Duration LAST_HOUR = Duration.ofHours(1);

    @Inject
    ReviewProjection projection;

    @Inject
    DataSource dataSource;

    @Test
    void anUnreadableSeatLookupFallsBackToCountingEveryCharge() {
        SpendWindow window = seatLookupRefused();
        SpendWindow.Usage before = lastHour(window);
        chargeASeat();

        assertEquals(before.calls() + 1, lastHour(window).calls(),
                "with the seat lookup refused, the seat's charge counts rather than the whole read failing open");
    }

    @Test
    void aChargeTheLedgerMarksAsASeatsStaysOutWhenTheSeatLookupIsUnreadable() {
        SpendWindow window = seatLookupRefused();
        SpendWindow.Usage before = lastHour(window);
        String runId = "run::github:TEST-acme/app:seat-ledger-" + UUID.randomUUID() + ":1";
        // A re-armed seat run: paid by a subscription, no pool member named.
        projection.recordCharges(ChargeCall.forRun(new RunSpend(runId, CallRefs.forRun(runId, "agent"),
                ChargeKind.BUILD, null), "TEST-RUN-MODEL", List.of(ChargeLine.seat(TokenType.INPUT, 1_000, 1L))));

        assertEquals(before.calls(), lastHour(window).calls(),
                "the ledger's own seat mark needs no lookup, so the fallback still leaves the seat's call out");
    }

    @Test
    void aGateAtTheCapRefusesWhenTheSeatLookupIsUnreadable() {
        SpendWindow window = seatLookupRefused();
        int calls = lastHour(window).calls();
        SpendGate gate = new SpendGate();
        gate.window = window;
        gate.policy = callCapOf(Math.max(calls, 1));
        if (calls == 0) {
            chargeASeat();
        }

        SpendGate.Decision decision = gate.decide();

        assertTrue(decision.refused(), "API-paid work at the cap is refused, not allowed on a degraded read");
        assertFalse(decision.ledgerUnreadable(), "the fallback read the ledger");
    }

    private static SpendWindow.Usage lastHour(SpendWindow window) {
        return window.since(Instant.now().minus(LAST_HOUR)).orElseThrow(
                () -> new AssertionError("the ledger is readable; only the seat lookup is refused"));
    }

    /** A seat's charge, with the seat member written to the real database. */
    private void chargeASeat() {
        UUID seat = UUID.randomUUID();
        String sql = "INSERT INTO harness_credential (id, label, type, base_url, api_key, enabled, auth_mode, erased_at)"
                + " VALUES (?, ?, 'TEST', 'https://TEST.invalid', NULL, FALSE, 'SUBSCRIPTION', now())";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, seat);
            ps.setString(2, "TEST-seat-fallback-" + seat);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("setup failed: " + sql, e);
        }
        String runId = "run::github:TEST-acme/app:seat-fallback-" + UUID.randomUUID() + ":1";
        projection.recordCharges(ChargeCall.forRun(new RunSpend(runId, CallRefs.forRun(runId, "agent"),
                ChargeKind.BUILD, seat.toString()), "TEST-RUN-MODEL",
                List.of(ChargeLine.unmetered(TokenType.INPUT, 1_000))));
    }

    private SpendWindow seatLookupRefused() {
        SpendWindow window = new SpendWindow();
        window.dataSource = refusingSeatLookups(dataSource);
        return window;
    }

    private static CapPolicy callCapOf(int cap) {
        return new CapPolicy() {
            @Override
            public OptionalLong spendCapMillicents() {
                return OptionalLong.empty();
            }

            @Override
            public OptionalInt callCap() {
                return OptionalInt.of(cap);
            }

            @Override
            public Duration window() {
                return LAST_HOUR;
            }
        };
    }

    /** The real pool, except that a statement naming {@code harness_credential} is refused at prepare time. */
    private static DataSource refusingSeatLookups(DataSource real) {
        return (DataSource) Proxy.newProxyInstance(SpendWindowSeatFallbackIT.class.getClassLoader(),
                new Class<?>[]{DataSource.class}, (proxy, method, args) -> {
                    Object result = invoke(real, method, args);
                    return result instanceof Connection connection ? refusing(connection) : result;
                });
    }

    private static Connection refusing(Connection real) {
        return (Connection) Proxy.newProxyInstance(SpendWindowSeatFallbackIT.class.getClassLoader(),
                new Class<?>[]{Connection.class}, (proxy, method, args) -> {
                    if ("prepareStatement".equals(method.getName()) && String.valueOf(args[0]).contains("harness_credential")) {
                        throw new SQLException("TEST-permission denied for table harness_credential");
                    }
                    return invoke(real, method, args);
                });
    }

    private static Object invoke(Object target, java.lang.reflect.Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException e) {
            throw e.getCause();
        }
    }
}
