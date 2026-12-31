package dev.codespire.harness.codex;

import dev.codespire.harness.FailureCause;
import dev.codespire.harness.ReportedFailure;
import dev.codespire.harness.RunEvent;
import dev.codespire.harness.RunEventSummary;
import dev.codespire.harness.TerminalOutcome;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A failed run names the error Codex printed, read through the real parser. */
class CodexOutcomesTest {

    private static final String AGENT_SPOKE =
            "{\"type\":\"item.completed\",\"item\":{\"type\":\"agent_message\",\"text\":\"TEST answer\"}}";

    private static final String REFUSAL = "Invalid prompt: your prompt was flagged as potentially violating our "
            + "usage policy. Please try again with a different prompt";

    private static final String DIGEST = "185745dea98dbd14b503f9565dd9c1207127019cd4801191daaa24b35888cac8";

    private static String error(String message) {
        return "{\"type\":\"error\",\"message\":\"" + message + "\"}";
    }

    @Test
    void theLastReportIdentifiesARefusalAfterOutputWithoutACode() {
        List<RunEvent> events = new ArrayList<>();
        for (String line : List.of(started("TEST-session"), AGENT_SPOKE, error("TEST earlier"), error(REFUSAL))) {
            events.addAll(adapter.parseAll(line));
        }
        RunEventSummary seen = RunEventSummary.of(events);
        assertTrue(seen.sawAnyOutput());
        assertEquals(FailureCause.HARNESS_EXIT_NONZERO, adapter.classifyReview(1, seen, "").cause().orElseThrow());
        TerminalOutcome outcome = adapter.classifyReview(1, seen, DIGEST);
        assertEquals(FailureCause.PROMPT_SAFETY_REFUSED, outcome.cause().orElseThrow());
        assertEquals(new ReportedFailure("", REFUSAL, "TEST-session"), outcome.reported());
        assertEquals("exit 1; codex reported: " + REFUSAL + "; codex session: TEST-session", outcome.detail());
        assertTrue(adapter.classifyReview(0, seen, DIGEST).succeeded());
        assertEquals("codex_login_failed", adapter.classifyReview(CodexLogin.LOGIN_FAILED, seen, DIGEST).reported().code());

        events.addAll(adapter.parseAll(error("TEST stream closed")));
        assertEquals(FailureCause.HARNESS_EXIT_NONZERO,
                adapter.classifyReview(1, RunEventSummary.of(events), DIGEST).cause().orElseThrow());
    }

    @Test
    void aVendorEnvelopeCanReportTheRefusalBeforeAnyOutput() {
        TerminalOutcome outcome = outcomeAfter("""
                {"type":"error","message":"{\\"error\\":{\\"message\\":\\"%s\\"}}"}""".formatted(REFUSAL));
        assertEquals(FailureCause.PROMPT_SAFETY_REFUSED, outcome.cause().orElseThrow());
        assertEquals(new ReportedFailure("", REFUSAL, ""), outcome.reported());
        assertEquals("exit 1, no output; codex reported: " + REFUSAL, outcome.detail());
    }

    @Test
    void aQuotationOrAnotherInvalidPromptIsAnOrdinaryExit() {
        assertEquals(FailureCause.HARNESS_EXIT_NONZERO,
                outcomeAfter(AGENT_SPOKE.replace("TEST answer", REFUSAL)).cause().orElseThrow());
        assertEquals(FailureCause.HARNESS_EXIT_NONZERO,
                outcomeAfter(AGENT_SPOKE, error("Invalid prompt: too long")).cause().orElseThrow());
    }

    private final CodexAdapter adapter = new CodexAdapter();

    private String detailAfter(String... lines) {
        TerminalOutcome outcome = outcomeAfter(lines);
        assertEquals(FailureCause.NO_MODEL_RESPONSE, outcome.cause().orElseThrow());
        return outcome.detail();
    }

    private TerminalOutcome outcomeAfter(String... lines) {
        List<RunEvent> events = new ArrayList<>();
        for (String line : lines) {
            adapter.parse(line).ifPresent(events::add);
        }
        return adapter.classifyReview(1, RunEventSummary.of(events), DIGEST);
    }

    /** The shape measured live on 2026-12-14: the vendor's JSON body is the message of the error line. */
    @Test
    void theVendorsRefusalIsNamed() {
        String detail = detailAfter("""
                {"type":"error","message":"{\\n  \\"error\\": {\\n    \\"code\\": \\"TEST_restricted\\",\\n    \\"message\\": \\"TEST this key cannot be used.\\"\\n  }\\n}"}""");

        assertEquals("exit 1, no output; codex reported: TEST_restricted: TEST this key cannot be used.", detail);
    }

    /** The dashboard shows the parts, so each one arrives on its own and the message keeps its words and its line ends. */
    @Test
    void theVendorsCodeItsMessageAndTheSessionAreReportedInParts() {
        TerminalOutcome outcome = outcomeAfter(started("TEST-01a0"), """
                {"type":"error","message":"{\\"error\\": {\\"code\\": \\"TEST_restricted\\", \\"message\\": \\"TEST refused.\\\\nSee https://TEST.example.invalid/billing.\\"}}"}""");

        assertEquals(new ReportedFailure("TEST_restricted", "TEST refused.\nSee https://TEST.example.invalid/billing.",
                "TEST-01a0"), outcome.reported());
    }

    @Test
    void aMessageLongerThanTheDetailsLineIsReportedWhole() {
        TerminalOutcome outcome = outcomeAfter("{\"type\":\"error\",\"message\":\"" + "x".repeat(1_000) + "\"}");

        assertEquals("x".repeat(1_000), outcome.reported().message());
        assertEquals("", outcome.reported().code(), "a plain text names no code, and none is made up");
    }

    /** A vendor that names only its code still names it, and the detail has no colon with nothing after it. */
    @Test
    void aCodeWithNoMessageIsReportedAsACode() {
        TerminalOutcome outcome = outcomeAfter("""
                {"type":"error","message":"{\\"error\\": {\\"code\\": \\"TEST_disabled\\", \\"message\\": null}}"}""");

        assertEquals(new ReportedFailure("TEST_disabled", "", ""), outcome.reported());
        assertEquals("exit 1, no output; codex reported: TEST_disabled", outcome.detail());
    }

    /** The timeline cuts the line, and a cut could divide a credential before the run worker looks for it. */
    @Test
    void theReportHoldsTheWholeErrorAndTheTimelineItsCutLine() {
        String text = "x".repeat(5_000);
        List<RunEvent> events = adapter.parseAll("{\"type\":\"error\",\"message\":\"" + text + "\"}");

        assertEquals(2, events.size());
        assertFalse(events.getFirst().toString().contains(text));
        assertEquals(text, adapter.reported(RunEventSummary.of(events)).message());
    }

    /** The dashboard offers the way to the credential for a reported code, and never reads the joined line for it. */
    @Test
    void aFailedSignInIsReportedWithACodeOfItsOwn() {
        TerminalOutcome outcome = adapter.classify(CodexLogin.LOGIN_FAILED, RunEventSummary.of(List.of()));

        assertEquals(FailureCause.HARNESS_EXIT_NONZERO, outcome.cause().orElseThrow());
        assertEquals(new ReportedFailure("codex_login_failed", "Codex could not sign in with the run's credential.", ""),
                outcome.reported());
    }

    @Test
    void aRunThatReportedNothingHasNoParts() {
        assertEquals(ReportedFailure.NONE, outcomeAfter(AGENT_SPOKE).reported());
    }

    @Test
    void aPlainErrorIsKeptAsItCame() {
        assertEquals("exit 1, no output; codex reported: TEST stream closed",
                detailAfter("{\"type\":\"error\",\"message\":\"TEST stream  closed\"}"));
    }

    @Test
    void theLastErrorIsTheOneThatEndedTheRun() {
        assertEquals("exit 1, no output; codex reported: TEST second",
                detailAfter("{\"type\":\"error\",\"message\":\"TEST first\"}",
                        "{\"type\":\"error\",\"message\":\"TEST second\"}"));
    }

    @Test
    void aRunWithNoErrorSaysOnlyWhatIsKnown() {
        assertEquals("exit 1, no output", detailAfter("{\"type\":\"turn.started\"}"));
    }

    /** Seen live on 2026-12-18: the vendor flagged a request after the agent had already worked and answered. */
    @Test
    void anErrorAfterTheAgentSpokeIsNamedToo() {
        TerminalOutcome outcome = outcomeAfter(AGENT_SPOKE, "{\"type\":\"error\",\"message\":\"TEST prompt flagged\"}");

        assertEquals(FailureCause.HARNESS_EXIT_NONZERO, outcome.cause().orElseThrow());
        assertEquals("exit 1; codex reported: TEST prompt flagged", outcome.detail());
    }

    @Test
    void theSessionIsNamedForAReportToTheVendor() {
        String error = "{\"type\":\"error\",\"message\":\"TEST flagged\"}";

        assertEquals("exit 1; codex reported: TEST flagged; codex session: TEST-01a0",
                outcomeAfter(started("TEST-01a0"), AGENT_SPOKE, error).detail());
        assertEquals("exit 1, no output; codex reported: TEST flagged; codex session: TEST-01a0",
                detailAfter(started("TEST-01a0"), error));
    }

    @Test
    void onlyTheFirstSessionCounts() {
        assertEquals("exit 1; codex session: TEST-01a0",
                outcomeAfter(started("TEST-01a0"), AGENT_SPOKE, started("TEST-02b0")).detail());
    }

    @Test
    void aSessionThatIsNotAnIdIsLeftOut() {
        assertEquals("exit 1", outcomeAfter(started("TEST not an id"), AGENT_SPOKE).detail());
    }

    private static String started(String threadId) {
        return "{\"type\":\"thread.started\",\"thread_id\":\"" + threadId + "\"}";
    }

    @Test
    void aRunThatSpokeAndReportedNoErrorSaysOnlyItsExit() {
        assertEquals("exit 1", outcomeAfter(AGENT_SPOKE).detail());
    }

    @Test
    void aLongErrorIsCut() {
        String detail = detailAfter("{\"type\":\"error\",\"message\":\"" + "x".repeat(1_000) + "\"}");

        assertTrue(detail.endsWith("…") && detail.length() < 450, detail);
    }
}
