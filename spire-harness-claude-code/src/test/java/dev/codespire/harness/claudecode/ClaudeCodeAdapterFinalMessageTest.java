package dev.codespire.harness.claudecode;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The Claude Code arm's final message: the {@code result} text of a successful result line, the backup a reply run
 * falls back to when the agent said its answer and wrote no file (seen live on 2026-12-14).
 */
class ClaudeCodeAdapterFinalMessageTest {

    private final ClaudeCodeAdapter adapter = new ClaudeCodeAdapter();

    private static String resultLine(boolean error, String text) {
        return "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":" + error + ",\"result\":\"" + text
                + "\",\"usage\":{\"input_tokens\":3,\"output_tokens\":1},\"session_id\":\"TEST-session\"}";
    }

    @Test
    void aSuccessfulResultLineCarriesTheFinalMessage() {
        assertEquals(Optional.of("TEST-the reply the agent said and did not write"),
                adapter.finalMessage(resultLine(false, "TEST-the reply the agent said and did not write")));
    }

    /** An error result's text is the CLI's error, never an answer to post. */
    @Test
    void anErrorResultCarriesNoFinalMessage() {
        assertEquals(Optional.empty(), adapter.finalMessage(resultLine(true, "API Error: TEST")));
    }

    @Test
    void aLineThatIsNotAResultCarriesNoFinalMessage() {
        String assistant = "{\"type\":\"assistant\",\"message\":{\"role\":\"assistant\",\"content\":"
                + "[{\"type\":\"text\",\"text\":\"TEST-said in passing\"}]},\"result\":\"TEST-not a result\"}";

        assertEquals(Optional.empty(), adapter.finalMessage(assistant));
        assertEquals(Optional.empty(), adapter.finalMessage("TEST not json"));
    }

    @Test
    void aBlankResultCarriesNoFinalMessage() {
        assertEquals(Optional.empty(), adapter.finalMessage(resultLine(false, "  ")));
    }
}
