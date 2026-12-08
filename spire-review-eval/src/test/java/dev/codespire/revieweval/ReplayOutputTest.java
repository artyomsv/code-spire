package dev.codespire.revieweval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The replay file must be what score.mjs and the hand matching read: lib.mjs's {@code validateAnswer} accepts an
 * object with a text summary and a findings array whose entries have a non-empty path, a positive integer line, one
 * of five severities and a non-empty message.
 */
class ReplayOutputTest {

    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final Set<String> SEVERITIES = Set.of("BLOCKER", "MAJOR", "MINOR", "INFO", "NIT");

    private static ReplayOutput.Run run() {
        return run("catalog", null);
    }

    private static ReplayOutput.Run run(String effortSetting, String sentEffort) {
        EvalOptions options = EvalOptions.from(Map.of("REVIEW_EVAL_TAG", "TEST-tag", "REVIEW_EVAL_DEPTH", "thorough",
                "REVIEW_EVAL_PROVIDER_TYPE", "openai", "REVIEW_EVAL_BASE_URL", "https://TEST.invalid/v1",
                "REVIEW_EVAL_MODEL", "TEST-model", "REVIEW_EVAL_PR_DIR", "TEST-prs",
                "REVIEW_EVAL_REASONING_EFFORT", effortSetting));
        return new ReplayOutput.Run(options, "TEST-model", sentEffort);
    }

    private static ReviewResult result() {
        Finding withAgent = new Finding("TEST/src/Main.java", new LineRange(12, 14), Severity.MAJOR, null,
                "TEST message", null, null, "TEST scenario", "tests");
        Finding plain = new Finding("TEST/README.md", new LineRange(3, 3), Severity.NIT, null, "TEST nit", null,
                null, null);
        return new ReviewResult(List.of(withAgent, plain), "TEST summary", null, false, false, List.of(), List.of(),
                List.of(), List.of(), 1, 2, List.of(new FailedAgent("security", "the call failed")));
    }

    private static List<MeteredCalls.CallRecord> calls() {
        return List.of(MeteredCalls.CallRecord.answered("agent:tests", ModelUsage.of("TEST-model", 100, 20), 300L),
                MeteredCalls.CallRecord.answered("verify", ModelUsage.of("TEST-model", 50, 5), 120L));
    }

    @Test
    void writesWhatValidateAnswerAccepts() throws Exception {
        JsonNode root = MAPPER.readTree(ReplayOutput.json(result(), run(), calls()));

        assertTrue(root.path("summary").isTextual());
        assertTrue(root.path("findings").isArray());
        assertEquals(2, root.path("findings").size());
        for (JsonNode finding : root.path("findings")) {
            assertFalse(finding.path("path").asText().isEmpty());
            assertTrue(finding.path("line").isInt() && finding.path("line").asInt() >= 1);
            assertTrue(SEVERITIES.contains(finding.path("severity").asText()), finding.toString());
            assertFalse(finding.path("message").asText().isEmpty());
        }
    }

    @Test
    void keepsTheFindingsOrderAndTheirParts() throws Exception {
        JsonNode first = MAPPER.readTree(ReplayOutput.json(result(), run(), calls())).path("findings").get(0);

        assertEquals("TEST/src/Main.java", first.path("path").asText());
        assertEquals(12, first.path("line").asInt());
        assertEquals(14, first.path("endLine").asInt());
        assertEquals("tests", first.path("agent").asText());
        assertFalse(first.has("category"), "an absent part is left out, not written as null");
    }

    @Test
    void recordsEachCallsTokensAndTheHeadsCost() throws Exception {
        JsonNode replay = MAPPER.readTree(ReplayOutput.json(result(), run(), calls())).path("replay");

        assertEquals("thorough", replay.path("depth").asText());
        assertEquals(420, replay.path("costMillicents").asLong());
        assertEquals(100, replay.path("calls").get(0).path("tokens").path("INPUT").asInt());
        assertEquals("security", replay.path("failedAgents").get(0).path("agent").asText());
        assertEquals(2, replay.path("verifyDropped").asInt());
    }

    @Test
    void recordsTheReasoningEffortSentAndWhereItCameFrom() throws Exception {
        JsonNode overridden = MAPPER.readTree(ReplayOutput.json(result(), run("high", "high"), calls())).path("replay");
        JsonNode catalog = MAPPER.readTree(ReplayOutput.json(result(), run("catalog", "medium"), calls()))
                .path("replay");
        JsonNode none = MAPPER.readTree(ReplayOutput.json(result(), run(), calls())).path("replay");

        assertEquals("high", overridden.path("reasoningEffort").asText());
        assertEquals("input", overridden.path("reasoningEffortFrom").asText());
        assertEquals("medium", catalog.path("reasoningEffort").asText());
        assertEquals("catalog", catalog.path("reasoningEffortFrom").asText());
        assertTrue(none.has("reasoningEffort") && none.path("reasoningEffort").isNull(),
                "no effort sent is written as null, so a scored run says so");
    }

    @Test
    void aHeadWithAnUnpricedCallHasNoTotal() {
        List<MeteredCalls.CallRecord> calls = List.of(MeteredCalls.CallRecord.failed("combined", null));

        assertNull(ReplayOutput.totalCost(calls));
    }

    @Test
    void endsWithALineBreakAndNamesNoLocalPath() {
        String json = ReplayOutput.json(result(), run(), calls());

        assertTrue(json.endsWith("\n"));
        assertFalse(json.contains(Path.of("").toAbsolutePath().toString()), "no runner path leaks into the file");
    }
}
