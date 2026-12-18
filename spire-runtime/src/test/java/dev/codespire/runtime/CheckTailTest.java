package dev.codespire.runtime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The output a failed check leaves for the operator and the retry prompt: its END, which names the failure. */
class CheckTailTest {
    /** Review of PR artyomsv/code-spire#184 (M-5): output past the budget drops its oldest text, never the final error. */
    @Test
    void theLastLineSurvivesOutputLongerThanTheBudget() {
        CheckTail tail = new CheckTail();
        for (int frame = 0; frame < 100; frame++) {
            tail.append("x".repeat(999) + "\n");
        }
        tail.append("TEST-final-error\n");

        List<String> lines = tail.lines();

        assertEquals("TEST-final-error", lines.getLast());
        assertTrue(lines.stream().mapToInt(line -> line.length() + 1).sum() <= CheckTail.CHARS);
    }

    /** A line cut where the oldest text was dropped is not shown as if it were whole. */
    @Test
    void aLineCutByTheBudgetIsDropped() {
        CheckTail tail = new CheckTail(10);
        tail.append("TEST-first-line\nTEST-b\n");

        assertEquals(List.of("TEST-b"), tail.lines());
    }

    @Test
    void shortOutputIsKeptWhole() {
        CheckTail tail = new CheckTail();
        tail.append("TEST-a\n");
        tail.append("TEST-b\n");

        assertEquals(List.of("TEST-a", "TEST-b"), tail.lines());
    }

    @Test
    void noMoreThanTheLastLinesAreKeptAndALongLineIsClipped() {
        StringBuilder log = new StringBuilder();
        for (int line = 0; line < CheckTail.LINES + 50; line++) {
            log.append("TEST-line-").append(line).append('\n');
        }
        log.append("y".repeat(CheckTail.LINE_CHARS + 500));

        List<String> lines = CheckTail.bounded(log.toString());

        assertEquals(CheckTail.LINES, lines.size());
        assertTrue(lines.getLast().endsWith("[clipped]"), "a line over the limit says that it was cut");
        assertEquals("TEST-line-" + (CheckTail.LINES + 49), lines.get(lines.size() - 2));
    }
}
