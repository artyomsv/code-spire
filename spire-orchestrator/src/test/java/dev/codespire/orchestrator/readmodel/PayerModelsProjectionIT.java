package dev.codespire.orchestrator.readmodel;

import dev.codespire.contract.review.TokenType;
import dev.codespire.orchestrator.llm.ChargeCall;
import dev.codespire.orchestrator.llm.ChargeKind;
import dev.codespire.orchestrator.llm.ChargeLine;
import dev.codespire.orchestrator.readmodel.PayerModels.ModelBadge;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** A list row names the newest model of each payer, with its vendor, so each of its two prices has a model. */
@QuarkusTest
class PayerModelsProjectionIT {

    private static final ChargeLine API = ChargeLine.metered(TokenType.INPUT, 7, 1_000_000L);
    private static final ChargeLine SEAT = ChargeLine.seat(TokenType.INPUT, 10, 300L);
    private static final ModelBadge CLAUDE = new ModelBadge("TEST-cat-a", "TEST-cat-a", "anthropic");
    private static final ModelBadge CODEX = new ModelBadge("TEST-cat-o", "TEST-cat-o", "openai");
    private static final String EPOCH = "1970-01-01T00:00:00Z";

    @Inject
    ReviewProjection projection;

    @Inject
    DataSource dataSource;

    private String reviewId;

    /** When a call was priced, and the first digit of its row id, which settles a tie. */
    private record Priced(String at, String idDigit) {
        static Priced at(String instant) {
            return new Priced(instant, "5");
        }
    }

    @BeforeEach
    void newReview() {
        long pr = ReviewFixtures.newPr();
        ReviewFixtures.seedCompletedReviewWithoutCharges(projection, pr);
        reviewId = ReviewFixtures.reviewIdFor(pr);
    }

    private void charge(String model, ChargeLine line, Priced priced) {
        String ref = "CANARY-payer-" + UUID.randomUUID();
        projection.recordCharges(ChargeCall.forReview(reviewId, ref, ChargeKind.REVIEW, model, List.of(line)));
        execute("UPDATE llm_charge SET priced_at = ?::timestamptz, id = ?::uuid WHERE call_ref = ?",
                priced.at(), priced.idDigit() + UUID.randomUUID().toString().substring(1), ref);
    }

    private void execute(String sql, String... values) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                ps.setString(i + 1, values[i]);
            }
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("setup failed: " + sql, e);
        }
    }

    private ReviewSummary row() {
        return projection.summaryOf(reviewId)
                .orElseThrow(() -> new AssertionError("no list row for " + reviewId));
    }

    /** The newest charge of each payer is written first, so the order of the rows cannot answer for the time. */
    @Test
    void eachPayerNamesItsNewestModelAndVendor() {
        charge("TEST-cat-a", API, Priced.at("1970-01-02T00:00:00Z"));
        charge("TEST-cat-retired", API, Priced.at("1970-01-01T00:00:00Z"));
        charge("TEST-cat-o", SEAT, Priced.at("1970-01-04T00:00:00Z"));
        charge("TEST-cat-retired", SEAT, Priced.at("1970-01-03T00:00:00Z"));

        assertEquals(new PayerModels(CLAUDE, CODEX), row().payerModels());
        assertEquals("TEST-cat-o", row().model());
    }

    /** The winner sits between two others, so neither the first nor the last row written can pass for it. */
    @Test
    void chargesPricedAtOneInstantAreSettledByTheirRowId() {
        charge("TEST-cat-retired", API, new Priced(EPOCH, "1"));
        charge("TEST-cat-a", API, new Priced(EPOCH, "f"));
        charge("TEST-cat-retired", API, new Priced(EPOCH, "2"));
        charge("TEST-cat-retired", SEAT, new Priced(EPOCH, "3"));
        charge("TEST-cat-o", SEAT, new Priced(EPOCH, "e"));
        charge("TEST-cat-retired", SEAT, new Priced(EPOCH, "4"));

        assertEquals(new PayerModels(CLAUDE, CODEX), row().payerModels());
        assertEquals("TEST-cat-a", row().model(), "the highest row id of both payers");
    }

    /** An alias and its model are one model, which is what lets the row show one icon. */
    @Test
    void anAliasCarriesTheModelItStandsFor() {
        charge("TEST-cat-a-dated", API, Priced.at(EPOCH));

        assertEquals(new PayerModels(new ModelBadge("TEST-cat-a-dated", "TEST-cat-a", "anthropic"), null),
                row().payerModels());
    }

    @Test
    void anUnknownModelKeepsItsOwnNameAndNoVendor() {
        String unknown = "TEST-payer-unknown-" + UUID.randomUUID();
        charge(unknown, SEAT, Priced.at(EPOCH));

        assertEquals(new PayerModels(null, new ModelBadge(unknown, unknown, "")), row().payerModels());
    }

    /** Each payer keeps a live charge, so its lookup runs and must pass over the newer purged one. */
    @Test
    void aPurgedChargeNeverNamesTheModel() {
        charge("TEST-cat-a", API, Priced.at(EPOCH));
        charge("TEST-cat-o", SEAT, Priced.at(EPOCH));
        charge("TEST-cat-retired", API, Priced.at("1970-01-02T00:00:00Z"));
        charge("TEST-cat-retired", SEAT, Priced.at("1970-01-02T00:00:00Z"));
        execute("UPDATE llm_charge SET archived_at = now() WHERE subject_id = ? AND model = ?", reviewId, "TEST-cat-retired");

        assertEquals(new PayerModels(CLAUDE, CODEX), row().payerModels());
    }
}
