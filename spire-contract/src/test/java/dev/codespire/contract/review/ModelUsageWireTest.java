package dev.codespire.contract.review;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The payer rides in the usage of every charged answer and of every outcome a worker stores. A worker, an orchestrator
 * and a stored outcome of different versions must still agree on the tokens.
 */
class ModelUsageWireTest {

    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /** The shape before the payer. */
    record OldModelUsage(String model, List<TokenCount> counts, int reportedTotal, boolean reconciled) {
    }

    @Test
    void anOldUsageNamesNoPayer() throws Exception {
        String old = mapper.writeValueAsString(new OldModelUsage("TEST-model",
                List.of(new TokenCount(TokenType.INPUT, 10)), 10, true));

        ModelUsage back = mapper.readValue(old, ModelUsage.class);

        assertNull(back.paidBy());
        assertNull(back.run());
        assertEquals(10, back.tokensOf(TokenType.INPUT));
    }

    @Test
    void aNewUsageDecodesIntoTheOldShape() throws Exception {
        String current = mapper.writeValueAsString(ModelUsage.of("TEST-model", 10, 5).withPaidBy("TEST-key-id"));

        assertEquals(15, mapper.readValue(current, OldModelUsage.class).reportedTotal());
    }

    @Test
    void thePayerRoundTripsAndChangesNothingElse() throws Exception {
        ModelUsage paid = ModelUsage.of("TEST-model", 10, 5).withPaidBy("TEST-key-id");

        ModelUsage back = mapper.readValue(mapper.writeValueAsString(paid), ModelUsage.class);

        assertEquals("TEST-key-id", back.paidBy());
        assertEquals(ModelUsage.of("TEST-model", 10, 5), back.withPaidBy(null));
    }

    /** Each wither keeps what the other one set: both are added to one call's usage, one after the other. */
    @Test
    void theRunRoundTripsBesideThePayer() throws Exception {
        ModelUsage paid = ModelUsage.of("TEST-model", 10, 5).withRun(2).withPaidBy("TEST-key-id").withRun(3);

        ModelUsage back = mapper.readValue(mapper.writeValueAsString(paid), ModelUsage.class);

        assertEquals(paid, back);
        assertEquals(3, back.run());
        assertEquals("TEST-key-id", back.paidBy());
        assertEquals(3, back.withPaidBy("TEST-other-key").run());
    }
}
