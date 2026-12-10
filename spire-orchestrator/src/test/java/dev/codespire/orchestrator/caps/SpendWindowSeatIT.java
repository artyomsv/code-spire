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
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The caps bind API-paid work only (operator decision 2026-12-02): a charge a subscription seat paid is in neither
 * axis, while an UNMETERED API charge (a self-hosted model, also zero cost) still counts a call.
 *
 * <p>Seen live on 2026-12-02: 41 calls in the window against a call cap of 40, seven of them a seat's zero-cost
 * calls, and every harness review on that seat was refused. Every assertion is a DELTA against a baseline, as in
 * {@link SpendWindowIT}: the read is deployment-wide and the module shares one database.
 */
@QuarkusTest
class SpendWindowSeatIT {

    private static final Duration LAST_HOUR = Duration.ofHours(1);
    private static final long METERED_RATE = 2_000L;

    @Inject
    SpendWindow window;

    @Inject
    ReviewProjection projection;

    @Inject
    DataSource dataSource;

    @Test
    void aSeatChargeIsInNeitherAxis() {
        SpendWindow.Usage before = lastHour();
        charge(seat(), ChargeLine.unmetered(TokenType.INPUT, 1_000_000));

        SpendWindow.Usage after = lastHour();
        assertEquals(before.calls(), after.calls(), "a seat's call is not the deployment's paid call");
        assertEquals(before.spentMillicents(), after.spentMillicents(), "and it spent nothing of the deployment's");
    }

    /**
     * A seat run cancelled by a push before it reported usage (seen live 2026-12-02): charged as an asserted zero now,
     * and as {@code UNKNOWN TOTAL 0} before. Both are the seat's, so neither counts, and a cancelled key run still does.
     */
    @Test
    void aCancelledSeatRunIsNotCountedAndACancelledKeyRunIs() {
        SpendWindow.Usage before = lastHour();
        charge(seat(), ChargeLine.unmetered(TokenType.TOTAL, 0));
        charge(seat(), ChargeLine.unknown(TokenType.TOTAL, 0));
        charge(apiKey(), ChargeLine.unknown(TokenType.TOTAL, 0));

        assertEquals(before.calls() + 1, lastHour().calls(), "only the key's cancelled call counts");
    }

    /**
     * A seat run re-armed before it finished is charged with no pool member, but the ledger still marks it a seat's.
     * It counts in neither axis, and as a seat call, so the gauge and the gate agree with the dashboard.
     */
    @Test
    void aSeatChargeWithNoPoolMemberIsStillTheSeats() {
        Instant hourAgo = Instant.now().minus(LAST_HOUR);
        SpendWindow.Usage before = lastHour();
        int seatsBefore = window.seatCallsSince(hourAgo).orElseThrow();
        charge(null, ChargeLine.seat(TokenType.INPUT, 10, 1L));

        assertEquals(before.calls(), lastHour().calls(), "the ledger says a seat paid it");
        assertEquals(seatsBefore + 1, window.seatCallsSince(hourAgo).orElseThrow(), "and it is a seat call");
    }

    /** The discriminating case: excluding every UNMETERED row would also free a self-hosted API model of the call cap. */
    @Test
    void anUnmeteredApiChargeStillCountsACall() {
        SpendWindow.Usage before = lastHour();
        charge(apiKey(), ChargeLine.unmetered(TokenType.INPUT, 1_000_000));
        charge(null, ChargeLine.unmetered(TokenType.INPUT, 1_000_000));

        assertEquals(before.calls() + 2, lastHour().calls(),
                "an unmetered API call is what the call cap exists to bound (ADR-023), with or without a pool key");
    }

    @Test
    void aMeteredChargeCountsOnBothAxes() {
        SpendWindow.Usage before = lastHour();
        charge(apiKey(), ChargeLine.metered(TokenType.INPUT, 1_000_000, METERED_RATE));

        SpendWindow.Usage after = lastHour();
        assertEquals(before.calls() + 1, after.calls(), "a key's call counts");
        assertEquals(before.spentMillicents() + METERED_RATE, after.spentMillicents(), "and so does its money");
    }

    /** The recovery bound reads the same rows: a seat's charge never held capacity, so capacity never waits on it. */
    @Test
    void aSeatChargeIsNotWhatCapacityWaitsOn() {
        Instant anchor = Instant.now().minus(Duration.ofMinutes(30)).truncatedTo(ChronoUnit.MILLIS);
        String seatRun = charge(seat(), ChargeLine.unmetered(TokenType.INPUT, 1_000_000));
        backdate(seatRun, anchor);
        charge(apiKey(), ChargeLine.metered(TokenType.INPUT, 1_000_000, METERED_RATE));

        assertTrue(window.oldestChargeAt(anchor).map(anchor::isBefore).orElse(false),
                "the seat's older charge must not be the earliest one the cap waits on");
    }

    private SpendWindow.Usage lastHour() {
        return window.since(Instant.now().minus(LAST_HOUR)).orElseThrow(
                () -> new AssertionError("the ledger must be readable in this suite"));
    }

    /** One run's call through the production writer; returns the run id it was charged under. */
    private String charge(String credentialRef, ChargeLine line) {
        String runId = "run::github:TEST-acme/app:seat-cap-" + UUID.randomUUID() + ":1";
        projection.recordCharges(ChargeCall.forRun(new RunSpend(runId, CallRefs.forRun(runId, "agent"),
                ChargeKind.BUILD, credentialRef), "TEST-RUN-MODEL", List.of(line)));
        return runId;
    }

    /** An erased seat: never selectable by another suite, and its past charges must stay out of the window (V86). */
    private String seat() {
        return member("SUBSCRIPTION");
    }

    private String apiKey() {
        return member("API_KEY");
    }

    private String member(String authMode) {
        UUID id = UUID.randomUUID();
        String sql = "INSERT INTO harness_credential (id, label, type, base_url, api_key, enabled, auth_mode, erased_at)"
                + " VALUES (?, ?, 'TEST', 'https://TEST.invalid', NULL, FALSE, ?, now())";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setObject(1, id);
            ps.setString(2, "TEST-seat-cap-" + id);
            ps.setString(3, authMode);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("setup failed: " + sql, e);
        }
        return id.toString();
    }

    private void backdate(String runId, Instant priced) {
        String sql = "UPDATE llm_charge SET priced_at = ? WHERE subject_id = ?";
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setTimestamp(1, java.sql.Timestamp.from(priced));
            ps.setString(2, runId);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("setup failed: " + sql, e);
        }
    }
}
