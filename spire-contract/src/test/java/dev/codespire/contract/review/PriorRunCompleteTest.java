package dev.codespire.contract.review;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Whether the last posted review read the whole change (round-aware re-review, slice 2). */
class PriorRunCompleteTest {

    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private static PriorRun prior() {
        return new PriorRun("abcdef1", "TEST-thread", List.of());
    }

    @Test
    void theShortConstructorsAreNotKnownComplete() {
        assertFalse(prior().complete());
        assertFalse(new PriorRun("abcdef1", "TEST-thread", List.of(), List.of()).complete());
    }

    @Test
    void withDecidedKeepsComplete() {
        assertTrue(prior().withComplete(true).withDecided(List.of()).complete());
    }

    @Test
    void aMessageWithoutTheFieldReadsNotComplete() throws Exception {
        ObjectNode json = (ObjectNode) mapper.readTree(mapper.writeValueAsString(prior().withComplete(true)));
        assertTrue(mapper.treeToValue(json, PriorRun.class).complete());
        json.remove("complete");
        assertFalse(mapper.treeToValue(json, PriorRun.class).complete());
    }
}
