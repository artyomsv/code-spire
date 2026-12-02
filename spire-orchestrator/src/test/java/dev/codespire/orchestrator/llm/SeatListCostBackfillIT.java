package dev.codespire.orchestrator.llm;

import dev.codespire.contract.review.TokenType;
import dev.codespire.orchestrator.readmodel.ReviewDetail;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** Earlier seat charges get a list price once, and nothing that is money moves. */
@QuarkusTest
class SeatListCostBackfillIT {

    private static final String REVIEW = "review::TEST-WS/TEST-seat-backfill#1";

    /** The test catalog's model: INPUT is 1 millicent per million tokens. */
    private static final String PRICED = "TEST-cat-o";

    @Inject
    SeatListCostBackfill backfill;

    @Inject
    ReviewProjection ledger;

    @Inject
    DataSource dataSource;

    @AfterEach
    void removeOwnedRows() {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("DELETE FROM llm_charge WHERE subject_id = ?")) {
            ps.setString(1, REVIEW);
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("could not remove the test's charges", e);
        }
    }

    private void charge(ChargeLine line) {
        ledger.recordCharges(ChargeCall.forReview(REVIEW, "CANARY-seat-backfill", ChargeKind.REVIEW, PRICED, List.of(line)));
    }

    private ReviewDetail.ChargeLineView onlyLine() {
        List<ReviewDetail.ChargeLineView> lines = ledger.chargeLines(REVIEW);
        assertEquals(1, lines.size());
        return lines.getFirst();
    }

    @Test
    void anUnlistedSeatLineIsFilledAndItsRealCostStaysZero() {
        charge(ChargeLine.seat(TokenType.INPUT, 5_000_000, null));

        backfill.fill();

        assertEquals(5L, onlyLine().listCostMillicents());
        assertEquals(0L, onlyLine().costMillicents());
        assertEquals(0L, ledger.costOf(REVIEW).knownCostMillicents());
    }

    @Test
    void aLineAlreadyListedIsNeverRepriced() {
        charge(ChargeLine.seat(TokenType.INPUT, 5_000_000, 77L));

        backfill.fill();

        assertEquals(77L, onlyLine().listCostMillicents());
    }

    @Test
    void anUnsplitTotalStaysUnknown() {
        charge(ChargeLine.seat(TokenType.TOTAL, 300, null));

        backfill.fill();

        assertNull(onlyLine().listCostMillicents());
    }

    /** A self-hosted model charges zero as a seat does, and has no API price to show. */
    @Test
    void anUnmeteredApiLineIsNotASeats() {
        charge(ChargeLine.unmetered(TokenType.INPUT, 5_000_000));

        backfill.fill();

        assertNull(onlyLine().listCostMillicents());
    }

    /** It runs at startup, so a fault must not stop the service. */
    @Test
    void aPricingFaultDoesNotEscape() {
        charge(ChargeLine.seat(TokenType.INPUT, 5_000_000, null));
        SeatListCostBackfill failing = new SeatListCostBackfill();
        failing.dataSource = dataSource;
        failing.pricer = new LlmModelPricer() {
            @Override
            public Long listCost(String model, TokenType type, int tokens) {
                throw new IllegalStateException("TEST pricing fault");
            }
        };

        assertEquals(0, failing.fill());
        assertNull(onlyLine().listCostMillicents());
    }
}
