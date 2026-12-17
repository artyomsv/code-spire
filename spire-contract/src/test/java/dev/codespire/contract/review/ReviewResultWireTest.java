package dev.codespire.contract.review;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code omittedFiles} on a nested wire type that {@code ContractSchemaSnapshotTest} does not reach, and that the
 * worker also stores in its idempotency table. Both directions of a rolling upgrade must decode.
 */
class ReviewResultWireTest {

    // As the services read the bus and the idempotency store: Quarkus leaves FAIL_ON_UNKNOWN_PROPERTIES off.
    private final ObjectMapper mapper = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);

    /** The shape an older service decodes into. */
    record OldReviewResult(List<Finding> findings, String summary, ModelUsage usage,
                           boolean truncated, boolean degraded) {
    }

    @Test
    void anOldResultDecodesWithNoOmittedFiles() throws Exception {
        String legacy = """
                {"findings":[],"summary":"TEST summary","usage":null,"truncated":true,"degraded":false}""";

        ReviewResult back = mapper.readValue(legacy, ReviewResult.class);

        assertEquals(List.of(), back.omittedFiles(), "never null, so every reader can iterate it");
        assertTrue(back.truncated());
    }

    @Test
    void aNewResultDecodesIntoTheOldShape() throws Exception {
        ReviewResult current = new ReviewResult(List.of(), "TEST summary", null, true, false)
                .withOmittedFiles(List.of("src/TEST-A.java"));

        OldReviewResult old = mapper.readValue(mapper.writeValueAsString(current), OldReviewResult.class);

        assertTrue(old.truncated(), "an older reader still sees the review as partial");
        assertEquals("TEST summary", old.summary());
    }

    /** Review quality 7b: a result written before the self-check count decodes as nothing removed. */
    @Test
    void anOldResultDecodesWithNothingRemovedByAVerifyPass() throws Exception {
        String legacy = """
                {"findings":[],"summary":"TEST summary","usage":null,"truncated":false,"degraded":false,\
                "unprovenDropped":1}""";

        ReviewResult back = mapper.readValue(legacy, ReviewResult.class);

        assertEquals(0, back.verifyDropped());
        assertEquals(1, back.unprovenDropped());
    }

    @Test
    void theVerifyCountRoundTrips() throws Exception {
        ReviewResult current = new ReviewResult(List.of(), "TEST summary", null).withVerifyDropped(3);

        assertEquals(3, mapper.readValue(mapper.writeValueAsString(current), ReviewResult.class).verifyDropped());
    }

    /** CLAUDE.md, "Adding a component to a wire record": every wither keeps the verify count (7b). */
    @Test
    void everyWitherKeepsTheVerifyCount() {
        ReviewResult result = new ReviewResult(List.of(), "TEST summary", null).withVerifyDropped(2);

        assertEquals(2, result.withTruncated(true).verifyDropped());
        assertEquals(2, result.withOmittedFiles(List.of("src/TEST-A.java")).verifyDropped());
        assertEquals(2, result.withClippedInputs(List.of("context")).verifyDropped());
        assertEquals(2, result.withRuleNotes(List.of("TEST rule note")).verifyDropped());
        assertEquals(2, result.withInputNotes(List.of("TEST input note")).verifyDropped());
        assertEquals(2, result.withSummary("TEST other").verifyDropped());
        assertEquals(2, result.withFindings(List.of()).verifyDropped());
        assertEquals(2, result.withUnprovenDropped(List.of(), 1).verifyDropped());
        assertEquals(1, result.withUnprovenDropped(List.of(), 1).unprovenDropped());
    }

    @Test
    void omittedFilesRoundTrip() throws Exception {
        ReviewResult current = new ReviewResult(List.of(), "TEST summary", null, true, false)
                .withOmittedFiles(List.of("src/TEST-A.java", "src/TEST-B.java"));

        assertEquals(current, mapper.readValue(mapper.writeValueAsString(current), ReviewResult.class));
    }

    /** CLAUDE.md, "Adding a component to a wire record": every wither keeps the new component. */
    @Test
    void everyWitherKeepsTheOmittedFiles() {
        List<String> omitted = List.of("src/TEST-A.java");
        ReviewResult result = new ReviewResult(List.of(), "TEST summary", null, true, false).withOmittedFiles(omitted);

        assertEquals(omitted, result.withTruncated(true).omittedFiles());
        assertEquals(omitted, result.withSummary("TEST other").omittedFiles());
        assertEquals(omitted, result.withFindings(List.of()).omittedFiles());
    }

    @Test
    void anOldResultDecodesWithNoClippedInputs() throws Exception {
        String legacy = """
                {"findings":[],"summary":"TEST summary","usage":null,"truncated":true,"degraded":false,\
                "omittedFiles":[]}""";

        ReviewResult back = mapper.readValue(legacy, ReviewResult.class);

        assertEquals(List.of(), back.clippedInputs(), "never null, so every reader can iterate it");
    }

    @Test
    void clippedInputsRoundTrip() throws Exception {
        ReviewResult current = new ReviewResult(List.of(), "TEST summary", null, true, false)
                .withClippedInputs(List.of("context", "prior_findings"));

        assertEquals(current, mapper.readValue(mapper.writeValueAsString(current), ReviewResult.class));
    }

    /** CLAUDE.md, "Adding a component to a wire record": every wither keeps the new component. */
    @Test
    void everyWitherKeepsTheClippedInputs() {
        List<String> clipped = List.of("context");
        ReviewResult result = new ReviewResult(List.of(), "TEST summary", null, true, false).withClippedInputs(clipped);

        assertEquals(clipped, result.withTruncated(true).clippedInputs());
        assertEquals(clipped, result.withOmittedFiles(List.of("src/TEST-A.java")).clippedInputs());
        assertEquals(clipped, result.withSummary("TEST other").clippedInputs());
        assertEquals(clipped, result.withFindings(List.of()).clippedInputs());
    }

    @Test
    void aCutContextAloneLeavesTheDiffWhole() {
        ReviewResult result = new ReviewResult(List.of(), "TEST summary", null, true, false)
                .withClippedInputs(List.of("context", "code_context", "prior_findings"));

        assertFalse(result.diffNotWhole());
    }

    @Test
    void aCutDiffIsNotWhole() {
        ReviewResult result = new ReviewResult(List.of(), "TEST summary", null, true, false)
                .withClippedInputs(List.of("context", ReviewResult.DIFF_INPUT));

        assertTrue(result.diffNotWhole());
    }

    @Test
    void anOmittedFileIsNotWholeEvenWithNoInputNamed() {
        ReviewResult result = new ReviewResult(List.of(), "TEST summary", null, true, false)
                .withClippedInputs(List.of("context")).withOmittedFiles(List.of("src/TEST-A.java"));

        assertTrue(result.diffNotWhole());
    }

    @Test
    void aClippedResultThatNamesNothingIsReadAsTheWorstCase() {
        assertTrue(new ReviewResult(List.of(), "TEST summary", null, true, false).diffNotWhole());
    }

    @Test
    void anUnclippedResultIsWhole() {
        assertFalse(new ReviewResult(List.of(), "TEST summary", null).diffNotWhole());
    }

    @Test
    void namingOmittedFilesDoesNotItselfMarkTheResultTruncated() {
        ReviewResult result = new ReviewResult(List.of(), "TEST summary", null).withOmittedFiles(List.of("src/TEST-A.java"));

        assertFalse(result.truncated());
    }

    /** Slice 4: every wither keeps the count the round limit held back. */
    @Test
    void everyWitherKeepsTheLimitHeldCount() {
        ReviewResult result = new ReviewResult(List.of(), "TEST summary", null).withLimitHeld(2);

        assertEquals(2, result.withTruncated(true).limitHeld());
        assertEquals(2, result.withOmittedFiles(List.of("src/TEST-A.java")).limitHeld());
        assertEquals(2, result.withClippedInputs(List.of("context")).limitHeld());
        assertEquals(2, result.withRuleNotes(List.of("TEST rule note")).limitHeld());
        assertEquals(2, result.withInputNotes(List.of("TEST input note")).limitHeld());
        assertEquals(2, result.withSummary("TEST other").limitHeld());
        assertEquals(2, result.withFindings(List.of()).limitHeld());
        assertEquals(2, result.withUnprovenDropped(List.of(), 1).limitHeld());
        assertEquals(2, result.withVerifyDropped(1).limitHeld());
        assertEquals(2, result.withFailedAgents(List.of()).limitHeld());
        assertEquals(2, result.withDeltaFrom("TEST-head").limitHeld());
        assertEquals(2, result.withDeclinedMatched(List.of()).limitHeld());
    }

    /** Slice 4: a result written before the round limit decodes with nothing held back, and the count round-trips. */
    @Test
    void theLimitHeldCountRoundTripsAndDefaultsToZero() throws Exception {
        ReviewResult held = new ReviewResult(List.of(), "TEST summary", null).withLimitHeld(3);
        assertEquals(3, mapper.readValue(mapper.writeValueAsString(held), ReviewResult.class).limitHeld());
        String legacy = mapper.writeValueAsString(new ReviewResult(List.of(), "TEST summary", null))
                .replace(",\"limitHeld\":0", "");
        assertFalse(legacy.contains("limitHeld"));
        assertEquals(0, mapper.readValue(legacy, ReviewResult.class).limitHeld());
    }

    /** Severity ladder: a result stored before it decodes with nothing deferred, and the findings round-trip. */
    @Test
    void theDeferredFindingsRoundTripAndDefaultToNone() throws Exception {
        List<Finding> deferred = List.of(new Finding("src/TEST-A.java", new LineRange(3, 3), Severity.MAJOR, "TEST", null));
        ReviewResult current = new ReviewResult(List.of(), "TEST summary", null).withDeferred(deferred);

        assertEquals(deferred, mapper.readValue(mapper.writeValueAsString(current), ReviewResult.class).deferred());
        assertEquals(List.of(), mapper.readValue("{\"findings\":[],\"summary\":\"TEST summary\"}", ReviewResult.class)
                .deferred());
    }

    /** CLAUDE.md, "Adding a component to a wire record": every wither keeps the deferred findings, a new one too. */
    @Test
    void everyWitherKeepsTheDeferredFindings() throws Exception {
        List<Finding> deferred = List.of(new Finding("src/TEST-A.java", new LineRange(3, 3), Severity.MAJOR, "TEST", null));
        ReviewResult result = new ReviewResult(List.of(), "TEST summary", null).withDeferred(deferred);
        int checked = 0;
        for (java.lang.reflect.Method wither : ReviewResult.class.getMethods()) {
            if (!wither.getName().startsWith("with") || wither.getName().equals("withDeferred")) {
                continue;
            }
            Object[] arguments = java.util.Arrays.stream(wither.getParameterTypes()).map(type ->
                    type == boolean.class ? (Object) true : type == int.class ? (Object) 1
                            : type == List.class ? List.of() : "TEST").toArray();
            assertEquals(deferred, ((ReviewResult) wither.invoke(result, arguments)).deferred(), wither.getName());
            checked++;
        }
        assertTrue(checked >= 12, "the withers were found: " + checked);
    }
}
