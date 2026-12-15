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

    /** {@code declinedMatched} is nested too: a wither that drops it hides a finding the worker did not post (slice 3). */
    @Test
    void everyWitherKeepsDeclinedMatched() {
        List<DroppedMatch> dropped = List.of(new DroppedMatch("src/TEST-A.java", 4, Severity.MAJOR, "TEST message"));
        ReviewResult result = new ReviewResult(List.of(), "TEST summary", null).withDeclinedMatched(dropped);

        assertEquals(dropped, result.declinedMatched());
        assertEquals(dropped, result.withFailedAgents(FAILED).declinedMatched());
        assertEquals(dropped, result.withUnprovenDropped(List.of(), 1).declinedMatched());
        assertEquals(dropped, result.withVerifyDropped(1).declinedMatched());
        assertEquals(dropped, result.withInputNotes(List.of("TEST input note")).declinedMatched());
        assertEquals(dropped, result.withRuleNotes(List.of("TEST rule note")).declinedMatched());
        assertEquals(dropped, result.withTruncated(true).declinedMatched());
        assertEquals(dropped, result.withOmittedFiles(List.of("src/TEST-A.java")).declinedMatched());
        assertEquals(dropped, result.withClippedInputs(List.of("context")).declinedMatched());
        assertEquals(dropped, result.withSummary("TEST other").declinedMatched());
        assertEquals(dropped, result.withFindings(List.of()).declinedMatched());
        assertEquals(dropped, result.withDeltaFrom("be8c7b471609f9320fb0e738aa108721a04e9298").declinedMatched());
    }

    /**
     * {@code listed} is nested too: a wither that drops it hides from the body a finding the worker did not post
     * (artyomsv/code-spire#529).
     */
    @Test
    void everyWitherKeepsListed() {
        List<Finding> listed = List.of(new Finding("src/TEST-A.java", new LineRange(4, 4), Severity.MINOR,
                "TEST message", null));
        ReviewResult result = new ReviewResult(List.of(), "TEST summary", null).withListed(listed);

        assertEquals(listed, result.listed());
        assertEquals(listed, result.withFailedAgents(FAILED).listed());
        assertEquals(listed, result.withUnprovenDropped(List.of(), 1).listed());
        assertEquals(listed, result.withVerifyDropped(1).listed());
        assertEquals(listed, result.withInputNotes(List.of("TEST input note")).listed());
        assertEquals(listed, result.withRuleNotes(List.of("TEST rule note")).listed());
        assertEquals(listed, result.withTruncated(true).listed());
        assertEquals(listed, result.withOmittedFiles(List.of("src/TEST-A.java")).listed());
        assertEquals(listed, result.withClippedInputs(List.of("context")).listed());
        assertEquals(listed, result.withSummary("TEST other").listed());
        assertEquals(listed, result.withFindings(List.of()).listed());
        assertEquals(listed, result.withDeltaFrom("be8c7b471609f9320fb0e738aa108721a04e9298").listed());
        assertEquals(listed, result.withDeclinedMatched(List.of()).listed());
        assertEquals(listed, result.withLimitHeld(1).listed());
    }

    @Test
    void listedRoundTripsAndANullOrOldResultHasNone() throws Exception {
        List<Finding> listed = List.of(new Finding("src/TEST-A.java", new LineRange(4, 4), Severity.MINOR,
                "TEST message", null));
        ReviewResult back = mapper.readValue(mapper.writeValueAsString(
                new ReviewResult(List.of(), "TEST summary", null).withListed(listed)), ReviewResult.class);
        ReviewResult legacy = mapper.readValue("""
                {"findings":[],"summary":"TEST summary","usage":null,"truncated":false,"degraded":false}""",
                ReviewResult.class);

        assertEquals(listed, back.listed());
        assertEquals(List.of(), legacy.listed());
        assertEquals(List.of(), new ReviewResult(List.of(), "TEST summary", null).withListed(null).listed());
    }

    @Test
    void declinedMatchedRoundTripsAndAnOldResultHasNone() throws Exception {
        List<DroppedMatch> dropped = List.of(new DroppedMatch("src/TEST-A.java", 4, Severity.MAJOR, "TEST message"));
        ReviewResult back = mapper.readValue(mapper.writeValueAsString(
                new ReviewResult(List.of(), "TEST summary", null).withDeclinedMatched(dropped)), ReviewResult.class);
        ReviewResult legacy = mapper.readValue("""
                {"findings":[],"summary":"TEST summary","usage":null,"truncated":false,"degraded":false}""",
                ReviewResult.class);

        assertEquals(dropped, back.declinedMatched());
        assertEquals(List.of(), legacy.declinedMatched());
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
