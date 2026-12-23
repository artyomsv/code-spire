package dev.codespire.workspace;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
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
        String end = END_PREFIX + BaseMerge.label(baseTip);
        InputStream bytes = new BufferedInputStream(content);
        // One byte more than the longest mark is enough to tell a longer line from a mark; the rest is not kept.
        byte[] line = new byte[end.length() + 1];
        int length = 0;
        ConflictMarks marks = NONE;
        for (int next = bytes.read(); next >= 0; next = bytes.read()) {
            if (next == '\n') {
                marks = marks.with(text(line, length), end);
                length = 0;
            } else if (length < line.length) {
                line[length++] = (byte) next;
            }
        }
        return marks.with(text(line, length), end);
    }

    boolean any() {
        return openings > 0 || separators > 0 || ends > 0;
    }

    ConflictMarks plus(ConflictMarks other) {
        return new ConflictMarks(openings + other.openings, separators + other.separators, ends + other.ends);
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
