package dev.codespire.runworker;

import dev.codespire.harness.RunEvent;
import dev.codespire.harness.RunEventSummary;
import dev.codespire.harness.TokenBucket;
import dev.codespire.harness.UsageReport;
import dev.codespire.harness.codex.CodexAdapter;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunEventFoldTest {

    private static RunEvent.Usage usage(long total) {
        return new RunEvent.Usage(Instant.EPOCH, UsageReport.of(Map.of(TokenBucket.INPUT, total)));
    }

    @Test
    void keepsWhatTheAdaptersReadAndNothingElse() {
        RunEventFold fold = new RunEventFold();
        fold.accept(new RunEvent.Thinking(Instant.EPOCH, "hm"));
        fold.accept(new RunEvent.ToolUse(Instant.EPOCH, "shell", "ls"));
        fold.accept(new RunEvent.Output(Instant.EPOCH, "done"));
        fold.accept(usage(10));
        fold.accept(usage(25));

        RunEventSummary summary = fold.summary();
        assertTrue(summary.sawAnyOutput());
        assertEquals(2, summary.events().size(), "only the usage events are carried");
        assertEquals(2, fold.dropped());
    }

    /** The whole path on the worker: Codex's own lines, through the fold, to the detail an operator reads. */
    @Test
    void aCodexErrorAndItsSessionReachTheFailure() {
        CodexAdapter codex = new CodexAdapter();
        RunEventFold fold = new RunEventFold();
        for (String line : List.of(
                "{\"type\":\"thread.started\",\"thread_id\":\"TEST-01a0\"}",
                "{\"type\":\"turn.started\"}",
                "{\"type\":\"error\",\"message\":\"TEST reconnecting\"}",
                "{\"type\":\"item.completed\",\"item\":{\"type\":\"agent_message\",\"text\":\"TEST answer\"}}",
                "{\"type\":\"error\",\"message\":\"TEST prompt flagged\"}",
                "{\"type\":\"turn.failed\"}")) {
            codex.parse(line).ifPresent(fold::accept);
        }

        assertEquals("exit 1; codex reported: TEST prompt flagged; codex session: TEST-01a0",
                codex.classify(1, fold.summary()).detail());
        assertEquals(3, fold.dropped(), "turn.started, the replaced error and turn.failed");
    }

    @Test
    void theFirstStateThatSaysSomethingIsKept() {
        RunEventFold fold = new RunEventFold();
        RunEvent.StateChange session = new RunEvent.StateChange(Instant.EPOCH, "TEST-started", "TEST-01a0");
        fold.accept(new RunEvent.StateChange(Instant.EPOCH, "TEST-blank", ""));
        fold.accept(session);
        fold.accept(new RunEvent.StateChange(Instant.EPOCH, "item.completed", "file_change"));

        assertEquals(List.of(session), fold.summary().events(), "neither the blank one before nor the one after");
        assertEquals(2, fold.dropped());
    }

    @Test
    void aStreamWithNoOutputSaysSo() {
        RunEventFold fold = new RunEventFold();
        fold.accept(new RunEvent.ToolUse(Instant.EPOCH, "shell", "ls"));
        assertFalse(fold.summary().sawAnyOutput());
    }

    /** A vendor that refuses the request says why in this event and nowhere else. */
    @Test
    void theLastErrorOfTheStreamIsCarriedAndOtherStatesAreNot() {
        RunEventFold fold = new RunEventFold();
        RunEvent.StateChange last = new RunEvent.StateChange(Instant.EPOCH, "error", "TEST-refused");
        fold.accept(new RunEvent.StateChange(Instant.EPOCH, "turn.started", ""));
        fold.accept(new RunEvent.StateChange(Instant.EPOCH, "error", "TEST-first"));
        fold.accept(last);

        assertEquals(List.of(last), fold.summary().events());
        assertEquals(2, fold.dropped());
    }

    @Test
    void theUsageBoundKeepsTheFirstReportsAndAlwaysTheLatest() {
        // The usage reading compares later totals against earlier ones, so a bounded fold must keep
        // both ends: the first reports, and whatever came last. A stream that exceeds the bound is
        // not a harness reporting once per turn; it is the agent writing to the same stdout.
        RunEventFold fold = new RunEventFold();
        for (int i = 0; i < RunEventFold.MAX_USAGE_EVENTS + 50; i++) {
            fold.accept(usage(i));
        }
        RunEvent.Usage last = usage(999_999);
        fold.accept(last);

        RunEventSummary summary = fold.summary();
        assertEquals(RunEventFold.MAX_USAGE_EVENTS + 1, summary.events().size());
        assertSame(last, summary.events().get(summary.events().size() - 1));
        assertEquals(51, fold.dropped());
    }
}
