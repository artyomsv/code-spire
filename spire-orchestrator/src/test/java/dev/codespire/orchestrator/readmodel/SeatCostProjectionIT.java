package dev.codespire.orchestrator.readmodel;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.review.TokenType;
import dev.codespire.orchestrator.llm.ChargeCall;
import dev.codespire.orchestrator.llm.ChargeKind;
import dev.codespire.orchestrator.llm.ChargeLine;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A review's seat figures travel beside its real cost, on the list and on the live frame, and never inside it. */
@QuarkusTest
class SeatCostProjectionIT {

    private static final long ONE_MILLICENT_PER_TOKEN = 1_000_000L;

    @Inject
    ReviewProjection projection;

    @Inject
    CountedReviewFeed feed;

    @Inject
    ObjectMapper mapper;

    @Inject
    DataSource dataSource;

    private static ChargeCall call(long pr, String ref, ChargeLine... lines) {
        return callOn("TEST-MODEL", pr, ref, lines);
    }

    private static ChargeCall callOn(String model, long pr, String ref, ChargeLine... lines) {
        return ChargeCall.forReview(ReviewFixtures.reviewIdFor(pr), "CANARY-seat-" + pr + "-" + ref, ChargeKind.REVIEW,
                model, List.of(lines));
    }

    private ReviewSummary row(long pr) {
        return projection.summaryOf(ReviewFixtures.reviewIdFor(pr)).orElseThrow();
    }

    private static long newReview(ReviewProjection projection) {
        long pr = ReviewFixtures.newPr();
        ReviewFixtures.seedCompletedReviewWithoutCharges(projection, pr);
        return pr;
    }

    @Test
    void aReviewPaidBothWaysKeepsTheTwoFiguresApart() throws Exception {
        long pr = newReview(projection);
        List<String> frames = new ArrayList<>();
        ReviewProjection live = feed.projection(frames);

        live.recordCharges(call(pr, "seat", ChargeLine.seat(TokenType.INPUT, 10, 300L), ChargeLine.seat(TokenType.OUTPUT, 5, 200L)));
        live.recordCharges(call(pr, "api", ChargeLine.metered(TokenType.INPUT, 700, ONE_MILLICENT_PER_TOKEN)));

        assertEquals(new SeatCost(1, 1, 500, 0, 0), row(pr).seatCost());
        assertEquals(700, row(pr).costMillicents(), "a seat's list price is not spend");
        assertTrue(frames.contains(ReviewFixtures.reviewIdFor(pr)),
                "a charge tells an open list that the review changed: " + frames);
    }

    @Test
    void aSeatCallWithAnyUnlistedLineIsCountedOnce() {
        long pr = newReview(projection);
        projection.recordCharges(call(pr, "seat", ChargeLine.seat(TokenType.INPUT, 10, 300L),
                ChargeLine.seat(TokenType.OUTPUT, 5, null), ChargeLine.seat(TokenType.REASONING, 5, null)));

        assertEquals(new SeatCost(1, 0, 300, 1, 0), row(pr).seatCost());
    }

    /** Only an API call makes the real total partial; a seat call that reported nothing does not. */
    @Test
    void anUnpricedCallIsCountedForWhoeverPaid() {
        long pr = newReview(projection);
        projection.recordCharges(call(pr, "seat", ChargeLine.seatUnreported()));
        assertEquals(new SeatCost(1, 0, 0, 1, 0), row(pr).seatCost());

        projection.recordCharges(call(pr, "api", ChargeLine.unknown(TokenType.INPUT, 10)));

        assertEquals(new SeatCost(1, 1, 0, 1, 1), row(pr).seatCost());
        assertEquals(2, row(pr).unpricedCalls());
    }

    /** The row's own model is the newest of all, so the other payer's model needs its own place, vendor included. */
    @Test
    void aReviewPaidBothWaysNamesTheNewestModelOfEachPayer() {
        long pr = newReview(projection);
        projection.recordCharges(callOn("TEST-cat-old", pr, "api-old", ChargeLine.metered(TokenType.INPUT, 7, ONE_MILLICENT_PER_TOKEN)));
        projection.recordCharges(callOn("TEST-cat-a", pr, "api", ChargeLine.metered(TokenType.INPUT, 7, ONE_MILLICENT_PER_TOKEN)));
        projection.recordCharges(callOn("TEST-SEAT-MODEL", pr, "seat", ChargeLine.seat(TokenType.INPUT, 10, 300L)));

        assertEquals("TEST-SEAT-MODEL", row(pr).model());
        assertEquals(new PayerModels(new PayerModels.ModelBadge("TEST-cat-a", "anthropic"),
                new PayerModels.ModelBadge("TEST-SEAT-MODEL", "")), row(pr).payerModels());
    }

    @Test
    void aPayerWithNoCallHasNoModel() {
        long pr = newReview(projection);
        assertEquals(new PayerModels(null, null), row(pr).payerModels());

        // Not TEST-MODEL: other suites leave it in llm_model, and then it has a vendor.
        projection.recordCharges(callOn("TEST-SEAT-MODEL", pr, "seat", ChargeLine.seat(TokenType.INPUT, 10, 300L)));

        assertEquals(new PayerModels(null, new PayerModels.ModelBadge("TEST-SEAT-MODEL", "")), row(pr).payerModels());
    }

    @Test
    void aReviewWithNoChargeHasNoSeatCost() {
        assertEquals(new SeatCost(0, 0, 0, 0, 0), row(newReview(projection)).seatCost());
    }

    @Test
    void aPurgedChargeCountsNowhere() throws Exception {
        long pr = newReview(projection);
        projection.recordCharges(call(pr, "seat", ChargeLine.seat(TokenType.INPUT, 10, 300L)));
        assertEquals(1, row(pr).seatCost().seatCalls(), "the charge was there before the purge");

        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("UPDATE llm_charge SET archived_at = now() WHERE subject_id = ?")) {
            ps.setString(1, ReviewFixtures.reviewIdFor(pr));
            ps.executeUpdate();
        }

        assertEquals(new SeatCost(0, 0, 0, 0, 0), row(pr).seatCost());
        assertEquals(new PayerModels(null, null), row(pr).payerModels());
    }
}
