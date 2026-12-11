package dev.codespire.contract.review;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@code failedAgents} on a nested wire type that {@code ContractSchemaSnapshotTest} does not reach: every wither must
 * carry it, or a rebuild silently forgets that an agent failed and the review may approve.
 */
class ReviewResultTest {

    private static final List<FailedAgent> FAILED = List.of(new FailedAgent("tests", "the call failed: x"));

    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    @Test
    void everyWitherKeepsFailedAgents() {
        ReviewResult result = new ReviewResult(List.of(), "TEST summary", null).withFailedAgents(FAILED);

        assertEquals(FAILED, result.failedAgents());
        assertEquals(FAILED, result.withUnprovenDropped(List.of(), 1).failedAgents());
        assertEquals(FAILED, result.withVerifyDropped(1).failedAgents());
        assertEquals(FAILED, result.withInputNotes(List.of("TEST input note")).failedAgents());
        assertEquals(FAILED, result.withRuleNotes(List.of("TEST rule note")).failedAgents());
        assertEquals(FAILED, result.withTruncated(true).failedAgents());
        assertEquals(FAILED, result.withOmittedFiles(List.of("src/TEST-A.java")).failedAgents());
        assertEquals(FAILED, result.withClippedInputs(List.of("context")).failedAgents());
        assertEquals(FAILED, result.withSummary("TEST other").failedAgents());
        assertEquals(FAILED, result.withFindings(List.of()).failedAgents());
    }

    /**
     * {@code deltaFrom} is nested too: a wither that drops it posts a round that read only the delta without saying so
     * (round-aware re-review; two withers dropped it when it was added).
     */
    @Test
    void everyWitherKeepsDeltaFrom() {
        String head = "be8c7b471609f9320fb0e738aa108721a04e9298";
        ReviewResult result = new ReviewResult(List.of(), "TEST summary", null).withDeltaFrom(head);

        assertEquals(head, result.deltaFrom());
        assertEquals(head, result.withFailedAgents(FAILED).deltaFrom());
        assertEquals(head, result.withUnprovenDropped(List.of(), 1).deltaFrom());
        assertEquals(head, result.withVerifyDropped(1).deltaFrom());
        assertEquals(head, result.withInputNotes(List.of("TEST input note")).deltaFrom());
        assertEquals(head, result.withRuleNotes(List.of("TEST rule note")).deltaFrom());
        assertEquals(head, result.withTruncated(true).deltaFrom());
        assertEquals(head, result.withOmittedFiles(List.of("src/TEST-A.java")).deltaFrom());
        assertEquals(head, result.withClippedInputs(List.of("context")).deltaFrom());
        assertEquals(head, result.withSummary("TEST other").deltaFrom());
        assertEquals(head, result.withFindings(List.of()).deltaFrom());
    }

    @Test
    void deltaFromRoundTripsAndAnOldResultHasNone() throws Exception {
        String head = "be8c7b471609f9320fb0e738aa108721a04e9298";
        ReviewResult back = mapper.readValue(mapper.writeValueAsString(
                new ReviewResult(List.of(), "TEST summary", null).withDeltaFrom(head)), ReviewResult.class);
        ReviewResult legacy = mapper.readValue("""
                {"findings":[],"summary":"TEST summary","usage":null,"truncated":false,"degraded":false}""",
                ReviewResult.class);

        assertEquals(head, back.deltaFrom());
        assertNull(legacy.deltaFrom());
    }

    @Test
    void anElevenArgResultHasNoFailedAgents() {
        ReviewResult result = new ReviewResult(List.of(), "TEST summary", null, false, false, List.of(), List.of(),
                List.of(), List.of(), 0, 0);

        assertEquals(List.of(), result.failedAgents());
    }

    @Test
    void failedAgentsRoundTripAndAnOldResultHasNone() throws Exception {
        ReviewResult result = new ReviewResult(List.of(), "TEST summary", null).withFailedAgents(FAILED);
        ReviewResult back = mapper.readValue(mapper.writeValueAsString(result), ReviewResult.class);
        ReviewResult legacy = mapper.readValue("""
                {"findings":[],"summary":"TEST summary","usage":null,"truncated":false,"degraded":false}""",
                ReviewResult.class);

        assertEquals(FAILED, back.failedAgents());
        assertEquals(List.of(), legacy.failedAgents());
    }
}
