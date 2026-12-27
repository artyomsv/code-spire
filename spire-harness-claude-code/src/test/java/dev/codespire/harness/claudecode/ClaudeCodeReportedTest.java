package dev.codespire.harness.claudecode;

import dev.codespire.harness.ReportedFailure;
import dev.codespire.harness.RunEvent;
import dev.codespire.harness.RunEventSummary;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** What an error result says of itself travels whole and in one piece, beside the timeline and not on it. */
class ClaudeCodeReportedTest {

    private static final String TEXT = "API Error: TEST-unreachable";

    private final ClaudeCodeAdapter adapter = new ClaudeCodeAdapter();

    private RunEventSummary seen(String... lines) {
        List<RunEvent> events = new ArrayList<>();
        for (String line : lines) {
            events.addAll(adapter.parseAll(line));
        }
        return RunEventSummary.of(events);
    }

    /** A cut in this module could divide a credential, and the run worker's scrub does not find half of one. */
    @Test
    void aLongTextIsReportedWhole() {
        String text = "x".repeat(5_000);

        assertEquals(text, adapter.reported(seen(ClaudeCodeLines.RESULT_ERROR.replace(TEXT, text))).message());
    }

    /** Only the whole report holds the text: a state change goes on the timeline, which a viewer reads. */
    @Test
    void theTextIsOnNoOtherEvent() {
        List<RunEvent> events = adapter.parseAll(ClaudeCodeLines.RESULT_ERROR);

        List<RunEvent> others = events.stream().filter(event -> !(event instanceof RunEvent.Reported)).toList();
        assertEquals(events.size() - 1, others.size());
        assertFalse(others.toString().contains(TEXT), others.toString());
    }

    @Test
    void aLaterReportWithNoTextTakesNothingFromTheOneBefore() {
        String second = ClaudeCodeLines.RESULT_ERROR.replace(TEXT, "")
                .replace("connection_failed", "TEST_second").replace("TEST-session", "TEST not an id");

        assertEquals(new ReportedFailure("TEST_second", "", ""),
                adapter.reported(seen(ClaudeCodeLines.RESULT_ERROR, second)));
    }

    @Test
    void aSuccessAfterAnErrorReportsNothing() {
        assertEquals(ReportedFailure.NONE,
                adapter.reported(seen(ClaudeCodeLines.RESULT_ERROR, ClaudeCodeLines.RESULT_SUCCESS)));
    }
}
