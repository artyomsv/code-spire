package dev.codespire.harness.codex;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.harness.RunEvent;

import java.time.Instant;
import java.util.Optional;

/** One item of Codex's stream, a message, a thought or a command, as the event of the timeline. */
final class CodexItems {

    /**
     * A tool's command line and its output are model-controlled text of unbounded length, and every
     * event becomes a row on an operator's timeline. Truncated on the way in rather than at every
     * later renderer.
     */
    private static final int MAX_SUMMARY_CHARS = 2_000;

    private CodexItems() {
    }

    /**
     * A command_execution arrives TWICE — once started, once completed — so the two halves map to
     * different events. Emitting the same ToolUse for both would double every shell command on the
     * timeline and make a run look twice as busy as it was.
     */
    static Optional<RunEvent> event(JsonNode node, String envelope, Instant at) {
        JsonNode item = node.path("item");
        String itemType = item.path("type").asText("");
        boolean completed = "item.completed".equals(envelope);

        return switch (itemType) {
            case "agent_message" -> completed
                    ? Optional.of(new RunEvent.Output(at, clip(item.path("text").asText(""))))
                    : Optional.empty();
            case "reasoning" -> completed
                    ? Optional.of(new RunEvent.Thinking(at, clip(item.path("text").asText(""))))
                    : Optional.empty();
            case "command_execution" -> Optional.of(completed
                    ? new RunEvent.ToolResult(at, "shell", failed(item),
                            clip(item.path("aggregated_output").asText("")))
                    : new RunEvent.ToolUse(at, "shell", clip(item.path("command").asText(""))));
            default -> Optional.of(new RunEvent.StateChange(at, clip(envelope), clip(itemType)));
        };
    }

    /** A command with no exit code yet has not failed; only a non-zero one has. */
    private static boolean failed(JsonNode item) {
        JsonNode exitCode = item.path("exit_code");
        return exitCode.isNumber() && exitCode.asInt() != 0;
    }

    static String clip(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= MAX_SUMMARY_CHARS ? text : text.substring(0, MAX_SUMMARY_CHARS) + "…";
    }
}
