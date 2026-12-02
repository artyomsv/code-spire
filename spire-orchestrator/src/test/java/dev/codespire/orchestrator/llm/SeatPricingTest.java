package dev.codespire.orchestrator.llm;

import dev.codespire.contract.llm.ModelParamProfile;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.TokenCount;
import dev.codespire.contract.review.TokenType;
import dev.codespire.contract.work.PayWith;
import dev.codespire.orchestrator.llm.catalog.CatalogTestDoubles;
import dev.codespire.orchestrator.llm.catalog.ModelSource;
import dev.codespire.orchestrator.llm.catalog.ResolvedModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * A seat's charge: the real cost is an asserted zero, and the list cost beside it is what the tokens cost on an API
 * key. An unknown list cost is null, never zero, which would read as "free on an API key too".
 */
class SeatPricingTest {

    private static final String MODEL = "TEST-seat-model";
    private static final int ONE_MILLION = 1_000_000;

    private static LlmModelPricer pricer(PricingMode mode, Map<TokenType, ModelRate> rates) {
        LlmModelPricer pricer = new LlmModelPricer();
        pricer.catalog = CatalogTestDoubles.testCatalog(new CatalogTestDoubles.FakeManualModels().with(
                new ResolvedModel(MODEL, "openai", "TEST seat", ModelSource.MANUAL, mode, rates, true,
                        ModelParamProfile.legacyDefault(), null)));
        return pricer;
    }

    private static ModelUsage input(int tokens) {
        return new ModelUsage(MODEL, List.of(new TokenCount(TokenType.INPUT, tokens)), tokens, true);
    }

    private static Long onlyListCost(LlmModelPricer pricer) {
        List<ChargeLine> lines = pricer.priceSeat(MODEL, input(ONE_MILLION));
        assertEquals(1, lines.size());
        ChargeLine line = lines.getFirst();
        assertEquals(0L, line.costMillicents(), "a seat's tokens cost nothing per token");
        assertEquals(PricingMode.UNMETERED, line.mode());
        assertEquals(PayWith.SUBSCRIPTION, line.paidBy());
        return line.listCostMillicents();
    }

    @Test
    void aSeatLineCostsNothingAndCarriesItsListPrice() {
        assertEquals(125_000L, onlyListCost(pricer(PricingMode.METERED, Map.of(TokenType.INPUT, ModelRate.rated(125_000)))));
    }

    @Test
    void aMissingRateIsAnUnknownListCost() {
        assertNull(onlyListCost(pricer(PricingMode.METERED, Map.of(TokenType.OUTPUT, ModelRate.rated(125_000)))));
    }

    @Test
    void aTypeMarkedNotBilledListsAtZero() {
        assertEquals(0L, onlyListCost(pricer(PricingMode.METERED, Map.of(TokenType.INPUT, ModelRate.notBilled()))));
    }

    @Test
    void anUnmeteredModelListsAtZero() {
        assertEquals(0L, onlyListCost(pricer(PricingMode.UNMETERED, Map.of())));
    }

    /** At a million tokens the product exceeds a long; the seat's charge must still be recorded. */
    @Test
    void anOverflowingRateIsAnUnknownListCost() {
        assertNull(onlyListCost(pricer(PricingMode.METERED, Map.of(TokenType.INPUT, ModelRate.rated(10_000_000_000_000L)))));
    }

    @Test
    void aCatalogReadFailureStillRecordsTheLineWithNoListCost() {
        LlmModelPricer pricer = new LlmModelPricer();
        pricer.catalog = CatalogTestDoubles.failingCatalog();

        assertNull(onlyListCost(pricer));
    }

    @Test
    void anUnsplitTotalHasNoListCost() {
        LlmModelPricer pricer = pricer(PricingMode.METERED, Map.of(TokenType.INPUT, ModelRate.rated(125_000)));

        List<ChargeLine> lines = pricer.priceSeat(MODEL,
                new ModelUsage(MODEL, List.of(new TokenCount(TokenType.TOTAL, 300)), 300, false));

        assertEquals(List.of(ChargeLine.seat(TokenType.TOTAL, 300, null)), lines);
    }

    @Test
    void unreportedUsageStaysUnknown() {
        LlmModelPricer pricer = pricer(PricingMode.METERED, Map.of(TokenType.INPUT, ModelRate.rated(125_000)));

        assertEquals(List.of(ChargeLine.seatUnreported()), pricer.priceSeat(MODEL, new ModelUsage(MODEL, List.of(), 0, true)));
        assertEquals(List.of(ChargeLine.seatUnreported()), pricer.priceSeat(MODEL, null));
        assertNull(ChargeLine.seatUnreported().costMillicents(), "unreported is not free");
    }
}
