package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * The listed note of new findings not posted (review quality increment 3, PR #527): one line per finding with its
 * place, severity and the start of its message, bounded in count, path and message length so the note has a size bound.
 */
final class DroppedFindingsNote {

    /** The most dropped findings the summary names one by one; the rest are counted. */
    static final int LISTED = 10;

    /** The most characters of a dropped finding's message the summary shows. */
    static final int MESSAGE_CHARS = 200;

    /** The most characters of a dropped finding's path (after escaping) the summary shows. */
    static final int PATH_CHARS = 200;

    /** The most UTF-16 units of a dropped finding's message read to build its excerpt. */
    static final int INPUT_CHARS = 4_000;

    /** The findings of {@code all} that are not in {@code kept}, in their order: the ones a bound did not post. */
    static List<Finding> dropped(List<Finding> all, List<Finding> kept) {
        return all.stream().filter(finding -> !kept.contains(finding)).toList();
    }

    /** Whether {@code text} and the drawn list of {@code dropped}, lead included, stay within the body budget together. */
    static boolean fits(String text, List<Finding> dropped) {
        return text.length() + drawn(dropped).length() <= NewFindingScope.BODY_BUDGET;
    }

    /**
     * The summary, then the list of the findings it did not post. The list travels as {@link ReviewResult#listed()}
     * and is drawn only here, at post time, so a finding a learned preference hid is not named
     * (artyomsv/code-spire#529). A result stored before that keeps its list inside the summary and has none here.
     */
    static String summaryAndList(ReviewResult review) {
        return (review.summary() == null ? "" : review.summary()) + drawn(review.listed());
    }

    /**
     * The lead sentence and the lines, or nothing when no finding is left to list: the lead is drawn here, after the
     * learned-preference filter, so it never announces a list the filter emptied.
     */
    static String drawn(List<Finding> listed) {
        if (listed.isEmpty()) {
            return "";
        }
        return (listed.size() == 1 ? " It is" : " They are") + " listed here:" + lines(listed);
    }

    /**
     * One quoted line per dropped finding: its place, severity and the start of its message on one line. The summary
     * was written before the bound, so it may describe these findings; this list is what the author can act on.
     * Escaping is left to the post, which escapes the finished comment once.
     */
    static String lines(List<Finding> dropped) {
        StringBuilder list = new StringBuilder();
        for (Finding finding : dropped.subList(0, Math.min(LISTED, dropped.size()))) {
            list.append("\n> - ").append(codeSpan(visible(finding.path()) + ":" + finding.range().startLine()))
                    .append(" (").append(label(finding.severity())).append("): ")
                    .append(oneLine(finding.message()));
        }
        if (dropped.size() > LISTED) {
            list.append("\n> - and ").append(dropped.size() - LISTED).append(" more");
        }
        return list.toString();
    }

    private static String label(Severity severity) {
        String name = severity.name();
        return name.charAt(0) + name.substring(1).toLowerCase(Locale.ROOT);
    }

    /**
     * The message on one line, cut at {@link #MESSAGE_CHARS}: a list item must not break the quoted note. Only line
     * breaks (with the blanks around them) become one space; whitespace inside a line is kept, so a quoted input
     * such as {@code a  b} reaches the author as written.
     */
    static String oneLine(String message) {
        // The input read is bounded too, so the work never depends on how long the model's message is.
        String raw = message == null ? "" : message;
        boolean inputCut = raw.length() > INPUT_CHARS;
        int keep = inputCut && Character.isHighSurrogate(raw.charAt(INPUT_CHARS - 1)) ? INPUT_CHARS - 1 : INPUT_CHARS;
        String text = (inputCut ? raw.substring(0, keep) : raw).strip();
        int end = text.length();
        StringBuilder out = new StringBuilder();
        StringBuilder blanks = new StringBuilder(); // spaces and tabs not yet known to stay (a line break drops them)
        int shown = 0;
        boolean afterBreak = false;
        int i = 0;
        while (i < end) {
            int c = text.codePointAt(i);
            i += Character.charCount(c); // every step moves on, whatever the character
            if (lineBreak(c)) {
                blanks.setLength(0);
                blanks.append(' ');
                afterBreak = true;
            } else if (afterBreak && Character.isWhitespace(c)) {
                continue;
            } else if (c == ' ' || c == '\t') {
                afterBreak = false;
                blanks.appendCodePoint(c);
            } else {
                afterBreak = false;
                if (shown + blanks.length() + 1 > MESSAGE_CHARS) {
                    return out.append(blanks, 0, Math.max(0, MESSAGE_CHARS - shown)) + "…";
                }
                out.append(blanks).appendCodePoint(c);
                shown += blanks.length() + 1;
                blanks.setLength(0);
            }
        }
        if (inputCut) {
            return out.append(blanks, 0, Math.min(blanks.length(), Math.max(0, MESSAGE_CHARS - shown))) + "…";
        }
        return out.toString(); // trailing blanks were stripped, or came before the end of the text
    }

    private static boolean lineBreak(int c) {
        return c == '\n' || c == '\r' || c == 0x0B || c == 0x0C || c == 0x85 || c == 0x2028 || c == 0x2029;
    }

    /** How many hex digits of the whole path's SHA-256 a cut path shows, so two cut paths almost never look the same. */
    static final int TAG_DIGITS = 8;

    /** What a cut path is shown with: before its tag, and between its tag and its end. */
    private static final String ELLIPSIS = "…";

    /**
     * The text, or when it is longer than {@code limit} code points: an ellipsis, a tag of the whole text, an ellipsis
     * and its end, {@code limit} code points in all. The end of a path names the file; the tag tells apart two long
     * paths that end the same (issue artyomsv/code-spire#529, item 5).
     */
    private static String cutFromStart(String text, int limit) {
        int length = text.codePointCount(0, text.length());
        if (length <= limit) {
            return text;
        }
        int tail = limit - TAG_DIGITS - ELLIPSIS.length() * 2;
        return ELLIPSIS + tagOf(text) + ELLIPSIS + text.substring(text.offsetByCodePoints(0, length - tail));
    }

    /** The first {@link #TAG_DIGITS} hex digits of the text's SHA-256. */
    private static String tagOf(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest).substring(0, TAG_DIGITS);
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is required of every Java runtime", e);
        }
    }


    /**
     * A model-supplied path with every backslash, control character and line separator written out as an escape, so a
     * line break in it can never start a line of its own in the posted note and two paths never look the same; then,
     * when longer than {@link #PATH_CHARS} code points, shown as an ellipsis, the first {@link #TAG_DIGITS} hex digits
     * of its SHA-256, an ellipsis and its end, {@link #PATH_CHARS} code points in all (the file name is at the end), so
     * with the message cut and the list cap the whole note has a size bound.
     */
    static String visible(String path) {
        StringBuilder out = new StringBuilder();
        path.codePoints().forEach(c -> {
            switch (c) {
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (Character.isISOControl(c) || Character.getType(c) == Character.LINE_SEPARATOR
                            || Character.getType(c) == Character.PARAGRAPH_SEPARATOR) {
                        out.append(String.format(Locale.ROOT, "\\u%04x", c));
                    } else {
                        out.appendCodePoint(c);
                    }
                }
            }
        });
        return cutFromStart(out.toString(), PATH_CHARS);
    }

    /** A Markdown code span that shows the text as is, backticks included: its fence is longer than any run inside. */
    static String codeSpan(String text) {
        int longest = 0;
        int run = 0;
        for (int i = 0; i < text.length(); i++) {
            run = text.charAt(i) == '`' ? run + 1 : 0;
            longest = Math.max(longest, run);
        }
        String fence = "`".repeat(longest + 1);
        String pad = text.startsWith("`") || text.endsWith("`") ? " " : "";
        return fence + pad + text + pad + fence;
    }

    private DroppedFindingsNote() {
    }
}
