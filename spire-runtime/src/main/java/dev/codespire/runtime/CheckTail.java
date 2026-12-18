package dev.codespire.runtime;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;

/**
 * The end of a check's output, as an arm keeps it while the output streams. The agent's code writes this text, so it
 * is bounded three ways: in lines, in the length of a line and in total size. The oldest text is dropped first: the
 * end names the failure. A line cut by the drop is left out rather than shown as if it were whole.
 *
 * <p>Every arm bounds a check's output with this class, so a verify result has one size whatever ran it.
 */
public final class CheckTail {
    public static final int LINES = 200;
    public static final int LINE_CHARS = 2000;
    public static final int CHARS = 64 * 1024;
    /** What a stream may hold before its oldest text goes: the kept size and one whole line more. */
    public static final int STREAM_BUDGET = CHARS + LINE_CHARS;
    private static final String CLIPPED = " [clipped]";

    private final StringBuilder log = new StringBuilder();
    private final int budget;
    private boolean cut;

    public CheckTail() {
        this(STREAM_BUDGET);
    }

    public CheckTail(int budget) {
        this.budget = budget;
    }

    public void append(String chunk) {
        log.append(chunk);
        if (log.length() <= budget) {
            return;
        }
        log.delete(0, log.length() - budget);
        cut = true;
    }

    public List<String> lines() {
        int firstWhole = cut ? log.indexOf("\n") + 1 : 0;
        return bounded(log.substring(firstWhole));
    }

    /** The last lines of {@code log} within the three bounds; a line over {@link #LINE_CHARS} is clipped and marked. */
    public static List<String> bounded(String log) {
        Deque<String> kept = new ArrayDeque<>();
        int total = 0;
        String[] lines = log.split("\\R");
        for (int i = lines.length - 1; i >= 0 && kept.size() < LINES; i--) {
            String line = lines[i].length() > LINE_CHARS ? lines[i].substring(0, LINE_CHARS) + CLIPPED : lines[i];
            if (total + line.length() + 1 > CHARS) {
                break;
            }
            kept.addFirst(line);
            total += line.length() + 1;
        }
        return List.copyOf(kept);
    }
}
