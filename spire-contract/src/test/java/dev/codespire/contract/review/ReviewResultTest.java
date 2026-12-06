package dev.codespire.contract.review;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
