package dev.codespire.harness.codex;

import dev.codespire.harness.FailureCause;
import dev.codespire.harness.RunEvent;
import dev.codespire.harness.RunEventSummary;
import dev.codespire.harness.TerminalOutcome;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A run that failed before the model said anything names the error Codex printed, read through the real parser. */
class CodexOutcomesTest {

    private final CodexAdapter adapter = new CodexAdapter();

    private String detailAfter(String... lines) {
        List<RunEvent> events = new ArrayList<>();
        for (String line : lines) {
            adapter.parse(line).ifPresent(events::add);
        }
        TerminalOutcome outcome = adapter.classify(1, RunEventSummary.of(events));
        assertEquals(FailureCause.NO_MODEL_RESPONSE, outcome.cause().orElseThrow());
        return outcome.detail();
    }

    /** The shape measured live on 2026-12-14: the vendor's JSON body is the message of the error line. */
    @Test
    void theVendorsRefusalIsNamed() {
        String detail = detailAfter("""
                {"type":"error","message":"{\\n  \\"error\\": {\\n    \\"code\\": \\"TEST_restricted\\",\\n    \\"message\\": \\"TEST this key cannot be used.\\"\\n  }\\n}"}""");

        assertEquals("exit 1, no output; codex reported: TEST_restricted: TEST this key cannot be used.", detail);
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

    @Test
    void aLongErrorIsCut() {
        String detail = detailAfter("{\"type\":\"error\",\"message\":\"" + "x".repeat(1_000) + "\"}");

        assertTrue(detail.endsWith("…") && detail.length() < 450, detail);
    }
}
