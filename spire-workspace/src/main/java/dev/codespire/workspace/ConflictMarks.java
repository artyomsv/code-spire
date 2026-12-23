package dev.codespire.workspace;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/**
 * How many conflict mark lines a file holds, counted in constant memory whatever the file's size. The merge that wrote
 * them is {@link BaseMerge}'s: git's own opening and separator lines, and an end line that names the base's commit.
 *
 * @param openings   lines that are exactly {@value #OPENING}
 * @param separators lines that are exactly {@value #SEPARATOR}; a Markdown heading can be underlined with one
 * @param ends       lines that start with this merge's own end mark: no text a repository holds by itself does
 */
record ConflictMarks(int openings, int separators, int ends) {

    static final ConflictMarks NONE = new ConflictMarks(0, 0, 0);

    private static final String OPENING = "<<<<<<< HEAD";

    private static final String SEPARATOR = "=======";

    private static final String END_PREFIX = ">>>>>>> ";

    /** Counts the marks of the merge of {@code baseTip}. The caller closes {@code content}. */
    static ConflictMarks in(InputStream content, String baseTip) throws IOException {
        Counter counter = new Counter(baseTip);
        content.transferTo(counter);
        return counter.marks();
    }

    /** Counts what is written to it, keeping only the start of the current line. */
    static final class Counter extends OutputStream {

        private final String end;

        private final byte[] line;

        private int length;

        private ConflictMarks marks = NONE;

        Counter(String baseTip) {
            end = END_PREFIX + BaseMerge.label(baseTip);
            // One byte more than the longest mark is enough to tell a longer line from a mark; the rest is not kept.
            line = new byte[end.length() + 1];
        }

        @Override
        public void write(int next) {
            if (next == '\n') {
                marks = marks();
                length = 0;
            } else if (length < line.length) {
                line[length++] = (byte) next;
            }
        }

        /** The marks so far, a last line without a line ending included. */
        ConflictMarks marks() {
            return marks.with(text(line, length), end);
        }
    }

    boolean any() {
        return openings > 0 || separators > 0 || ends > 0;
    }

    /** Whether more opening or separator lines are here than in {@code own}. */
    boolean exceeds(ConflictMarks own) {
        return openings > own.openings || separators > own.separators;
    }

    private ConflictMarks with(String line, String end) {
        if (line.startsWith(end)) {
            return new ConflictMarks(openings, separators, ends + 1);
        }
        return switch (line) {
            case OPENING -> new ConflictMarks(openings + 1, separators, ends);
            case SEPARATOR -> new ConflictMarks(openings, separators + 1, ends);
            default -> this;
        };
    }

    /** The line without the carriage return a Windows line ending leaves. */
    private static String text(byte[] line, int length) {
        int end = length > 0 && line[length - 1] == '\r' ? length - 1 : length;
        return new String(line, 0, end, StandardCharsets.ISO_8859_1);
    }
}
