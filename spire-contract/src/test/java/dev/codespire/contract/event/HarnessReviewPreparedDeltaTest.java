package dev.codespire.contract.event;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.event.IntegrationEvent.HarnessReviewPrepared;
import dev.codespire.contract.review.HarnessReviewInputs;
import dev.codespire.contract.review.ReviewRunBinding;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The prepared harness review names the head its agent diffs from (round-aware re-review, slice 2). */
class HarnessReviewPreparedDeltaTest {

    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    private static HarnessReviewPrepared prepared() {
        return new HarnessReviewPrepared("TEST-r-1", 5L, "sha", 2, ReviewRunBinding.Kind.REVIEW,
                HarnessReviewInputs.NONE);
    }

    @Test
    void theShortConstructorsCarryNoDelta() {
        assertNull(prepared().deltaFrom());
        assertNull(new HarnessReviewPrepared("TEST-r-1", 5L, "sha", 2, ReviewRunBinding.Kind.REVIEW,
                HarnessReviewInputs.NONE, null).deltaFrom());
    }

    @Test
    void theWithersKeepEachOther() {
        assertEquals("abcdef1", prepared().withDeltaFrom("abcdef1").withEntry(null).deltaFrom());
        assertEquals(prepared(), prepared().withDeltaFrom("abcdef1").withDeltaFrom(null));
    }

    @Test
    void theDeltaSurvivesTheWireAndItsAbsenceReadsAsNone() throws Exception {
        HarnessReviewPrepared event = prepared().withDeltaFrom("abcdef1");
        ObjectNode json = (ObjectNode) mapper.readTree(mapper.writeValueAsString(event));
        assertEquals(event, mapper.treeToValue(json, IntegrationEvent.class));
        json.remove("deltaFrom");
        assertNull(((HarnessReviewPrepared) mapper.treeToValue(json, IntegrationEvent.class)).deltaFrom());
    }
}
