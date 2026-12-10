package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.DiffLine;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.contract.scm.Hunk;
import dev.codespire.contract.scm.LineType;

import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/**
 * The re-review scope bound (review quality increment 3, design §3): on a review after an earlier posted one, a new
 * finding must sit on a line changed since the last reviewed head, unless it is MAJOR or above. Both review paths call
 * {@link #bound} after parsing, so the posted review, the stored result and a redelivery all see the same findings.
 * A dropped finding is counted in the summary; an unreachable prior head bounds nothing and says so.
 */
final class NewFindingScope {

    /** A file whose changed lines are unknown (binary or too large): every line of it is in scope. */
    static final Set<Integer> WHOLE_FILE = Set.of(-1);

    /** The most dropped findings the summary names one by one; the rest are counted. */
    static final int LISTED = 10;

    /** The most characters of a dropped finding's message the summary shows. */
    static final int MESSAGE_CHARS = 200;

    /** The most characters of a dropped finding's path (after escaping) the summary shows. */
    static final int PATH_CHARS = 200;

    /** The most UTF-16 units of a dropped finding's message read to build its excerpt. */
    static final int INPUT_CHARS = 4_000;

    /**
     * The most characters the summary and the listed note may reach together; above it the note is the count alone.
     * Below GitHub's 65,536-character review body, leaving room for the header and footer the post adds.
     */
    static final int BODY_BUDGET = 60_000;

    private NewFindingScope() {
    }

    /** The result with out-of-scope findings below MAJOR removed, and a note in the summary when it matters. */
    static ReviewResult bound(ReviewResult result, InterHeadDiff diff) {
        return switch (diff) {
            case InterHeadDiff.NotBounded ignored -> result;
            case InterHeadDiff.Unreachable unreachable -> unbounded(result, unreachable.priorHead());
            case InterHeadDiff.SameHead same -> keepOnly(result, Map.of(), "this head was reviewed before (`"
                    + shortSha(same.priorHead()) + "`)");
            case InterHeadDiff.Changed changed -> keepOnly(result, changed.newLines(), "they are on lines not changed "
                    + "since the previously reviewed head `" + shortSha(changed.priorHead()) + "`");
        };
    }

    /** Fails open: every finding stays. The note is written only when a finding below MAJOR could have been dropped. */
    private static ReviewResult unbounded(ReviewResult result, String priorHead) {
        if (result.degraded() || result.findings().stream().allMatch(f -> atLeastMajor(f.severity()))) {
            return result;
        }
        return result.withSummary(summaryOf(result) + "\n\n> **Note:** the previously reviewed head `"
                + shortSha(priorHead) + "` could not be compared, so new findings were not limited to lines changed "
                + "since it.");
    }

    private static ReviewResult keepOnly(ReviewResult result, Map<String, Set<Integer>> changed, String why) {
        if (result.findings().isEmpty()) { // a degraded result has none either
            return result;
        }
        List<Finding> kept = result.findings().stream()
                .filter(f -> atLeastMajor(f.severity()) || inScope(f, changed))
                .toList();
        int dropped = result.findings().size() - kept.size();
        if (dropped == 0) {
            return result;
        }
        String counted = "\n\n> **Note:** " + dropped + (dropped == 1 ? " new finding" : " new findings")
                + " below Major " + (dropped == 1 ? "was" : "were") + " not posted: " + why + ".";
        String listed = counted + " " + (dropped == 1 ? "It does not block, and it is listed here so it"
                : "They do not block, and they are listed here so they") + " can be fixed in this round:"
                + listOf(result.findings(), kept);
        String summary = summaryOf(result);
        // A summary that is already long gets the count alone, so the list never pushes a review body over a limit.
        String note = summary.length() + listed.length() <= BODY_BUDGET ? listed : counted;
        return result.withFindings(kept).withSummary(summary + note);
    }

    /**
     * One quoted line per dropped finding: its place, severity and the start of its message on one line. The summary
     * was written before the bound, so it may describe these findings; this list is what the author can act on.
     * Escaping is left to the post, which escapes the finished comment once.
     */
    private static String listOf(List<Finding> all, List<Finding> kept) {
        StringBuilder list = new StringBuilder();
        int dropped = 0;
        for (Finding finding : all) {
            if (kept.contains(finding)) {
                continue;
            }
            dropped++;
            if (dropped <= LISTED) {
                list.append("\n> - ").append(codeSpan(visible(finding.path()) + ":" + finding.range().startLine()))
                        .append(" (").append(label(finding.severity())).append("): ")
                        .append(oneLine(finding.message()));
            }
        }
        if (dropped > LISTED) {
            list.append("\n> - and ").append(dropped - LISTED).append(" more");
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

    /** The last {@code limit} code points, after an ellipsis when cut: the end of a path names the file. */
    private static String cutFromStart(String text, int limit) {
        int length = text.codePointCount(0, text.length());
        if (length <= limit) {
            return text;
        }
        return "…" + text.substring(text.offsetByCodePoints(0, length - limit));
    }


    /**
     * A model-supplied path with every backslash, control character and line separator written out as an escape, so a
     * line break in it can never start a line of its own in the posted note and two paths never look the same; then
     * cut to its last {@link #PATH_CHARS} characters (the file name is at the end), so with the message cut and the list
     * cap the whole note has a size bound.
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

    /** MAJOR and above may be new anywhere: a real bug found late is still worth a round. */
    static boolean atLeastMajor(Severity severity) {
        return severity == Severity.BLOCKER || severity == Severity.MAJOR;
    }

    /** True when any line of the finding's range is a changed line of its file. */
    static boolean inScope(Finding finding, Map<String, Set<Integer>> changed) {
        Set<Integer> lines = changed.get(finding.path());
        if (lines == null) {
            return false;
        }
        if (lines == WHOLE_FILE) {
            return true;
        }
        int start = finding.range().startLine();
        int end = Math.max(start, finding.range().endLine());
        // Walk the changed lines, never the range: a model-supplied range is not capped and may end at MAX_VALUE.
        for (int line : lines) {
            if (line >= start && line <= end) {
                return true;
            }
        }
        return false;
    }

    /**
     * The new-side lines each file changed: its added lines, and where lines were only removed, the line that now
     * stands at that place (the next line, or the last one at the end of a hunk). Context lines are not changes.
     */
    static Map<String, Set<Integer>> changedNewLines(List<FilePatch> patches) {
        Map<String, Set<Integer>> changed = new HashMap<>();
        for (FilePatch patch : patches) {
            if (patch.newPath() == null) {
                continue; // a deleted file: no finding can sit on it
            }
            if (patch.binary() || patch.tooLarge() || patch.hunks() == null) {
                changed.put(patch.newPath(), WHOLE_FILE);
                continue;
            }
            Set<Integer> lines = new TreeSet<>();
            for (Hunk hunk : patch.hunks()) {
                addHunk(hunk, lines);
            }
            changed.put(patch.newPath(), lines);
        }
        return changed;
    }

    private static void addHunk(Hunk hunk, Set<Integer> lines) {
        boolean afterRemoval = false;
        Integer lastNew = null;
        for (DiffLine line : hunk.lines()) {
            if (line.type() == LineType.REMOVED) {
                afterRemoval = true;
                continue;
            }
            if (line.type() == LineType.ADDED || afterRemoval) {
                lines.add(line.newLine());
            }
            afterRemoval = false;
            lastNew = line.newLine();
        }
        if (afterRemoval && lastNew != null) {
            lines.add(lastNew); // removed at the end of the hunk: the line before the removal marks the place
        }
    }

    private static String summaryOf(ReviewResult result) {
        return result.summary() == null ? "" : result.summary();
    }

    private static String shortSha(String sha) {
        return sha.length() > 7 ? sha.substring(0, 7) : sha;
    }
}
