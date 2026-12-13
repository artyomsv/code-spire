package dev.codespire.contract.port;

import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The most a forge accepts in one comment body, and the clip every {@link CommentSink} adapter applies before it sends
 * one (artyomsv/code-spire#529): a body over the limit is refused, and the whole post fails.
 *
 * <p>Limits are UTF-8 bytes. Bytes are never fewer than characters, so a byte limit holds whichever unit a forge
 * counts. Each adapter names its own forge's limit and the source of that figure (docs/UNVERIFIED.md).
 *
 * <p>A clipped body keeps its whole first line (a native review's run marker sits there, and the look-first matches
 * on it), never leaves a code fence open over the note, and ends with a note that says how much was left out.
 */
public final class ForgeBodyLimit {

    /** How far back from the cut a line end is looked for, so a cut lands between lines where it can. */
    private static final int LINE_WINDOW = 2_000;
    /** Bytes kept free beside the note, and how many times a cut is shrunk before only the note is sent. */
    private static final int SLACK = 16;
    private static final int ATTEMPTS = 8;
    /**
     * A fence opener or closer (CommonMark): up to three spaces, then three or more backticks or tildes. Possessive, so
     * a line that does not match is never rescanned at every shorter run (review of PR artyomsv/code-spire#542).
     */
    private static final Pattern FENCE = Pattern.compile("^ {0,3}(`{3,}+|~{3,}+)(.*+)$");

    private static final System.Logger LOG = System.getLogger(ForgeBodyLimit.class.getName());

    private ForgeBodyLimit() {
    }

    /**
     * What an adapter sends: {@code body} clipped to {@code limitBytes}, with a warning naming {@code where} (the pull
     * request) when it was cut, so an operator sees a clip without reading the comment.
     */
    public static String fit(String body, int limitBytes, String where) {
        String clipped = clip(body, limitBytes);
        if (clipped != body) { // clip returns the same instance when the body fits
            LOG.log(System.Logger.Level.WARNING, "A comment body for {0} was {1} bytes, over the limit of {2}: it was "
                    + "cut and ends with a note saying so", where, bytes(body), limitBytes);
        }
        return clipped;
    }

    /** {@code body} as it fits in the forge's {@code limitBytes}, with a note naming the cut; unchanged when it fits. */
    public static String clip(String body, int limitBytes) {
        return cut(body, limitBytes, "this comment was cut to fit the forge's size limit");
    }

    /**
     * {@code body} cut at a cap of the caller's own, not a forge's; unchanged when it fits. The note names {@code what}
     * ("summary") and its cap, so it never blames a forge limit that was not reached (review of PR
     * artyomsv/code-spire#542).
     */
    public static String capped(String body, int limitBytes, String what) {
        return cut(body, limitBytes, "this " + what + " was cut to its size cap");
    }

    private static String cut(String body, int limitBytes, String lead) {
        if (body == null) {
            return null;
        }
        int total = bytes(body);
        if (total <= limitBytes) {
            return body;
        }
        int room = limitBytes - note(lead, total).length() - SLACK;
        for (int attempt = 0; attempt < ATTEMPTS && room > 0; attempt++) {
            Kept kept = closed(body, kept(body, room));
            String out = literalTail(body, kept.prefix()) + kept.closer() + note(lead, total - bytes(kept.prefix()));
            int over = bytes(out) - limitBytes;
            if (over <= 0) {
                return out;
            }
            room -= over + SLACK;
        }
        String alone = note(lead, total).strip(); // nothing of the body fits: the note, as much of it as fits
        return alone.substring(0, prefixWithin(alone, Math.max(0, limitBytes)));
    }

    /**
     * {@code prefix} with every {@code <} outside a complete code span of a line cut in the middle written as
     * {@code &lt;}: the cut may drop the backtick that closed a span, and text the span kept literal would then be read
     * as HTML, while a span that kept its close still shows its code as written (review of PR
     * artyomsv/code-spire#542). The first line is never touched: its run marker is an HTML comment.
     */
    private static String literalTail(String body, String prefix) {
        boolean midLine = prefix.length() < body.length() && body.charAt(prefix.length()) != '\n'
                && body.charAt(prefix.length()) != '\r';
        int lineStart = prefix.lastIndexOf('\n') + 1;
        if (!midLine || lineStart == 0) {
            return prefix;
        }
        // A span may open on an earlier line of the paragraph, so its code is found from the paragraph's start.
        int from = Math.max(prefix.lastIndexOf("\n\n", lineStart - 1) + 2, prefix.indexOf('\n') + 1);
        boolean[] inSpan = spans(prefix, from);
        StringBuilder out = new StringBuilder(prefix.length() + SLACK).append(prefix, 0, lineStart);
        for (int at = lineStart; at < prefix.length(); at++) {
            char c = prefix.charAt(at);
            out.append(c == '<' && !inSpan[at - from] ? "&lt;" : String.valueOf(c));
        }
        return out.toString();
    }

    /**
     * Which characters of {@code text} from {@code from} on sit in a complete code span (CommonMark: a backtick run is
     * closed by the next run of the same length; an opener with no close is plain text). One pass collects the runs
     * and each length's queue is consumed once, so a line of many runs stays linear (review of PR
     * artyomsv/code-spire#542).
     */
    private static boolean[] spans(String text, int from) {
        List<int[]> runs = backtickRuns(text, from);
        Map<Integer, ArrayDeque<Integer>> byLength = new HashMap<>();
        for (int index = 0; index < runs.size(); index++) {
            byLength.computeIfAbsent(runs.get(index)[1], length -> new ArrayDeque<>()).add(index);
        }
        boolean[] inSpan = new boolean[text.length() - from];
        int next = 0;
        while (next < runs.size()) {
            int[] open = runs.get(next);
            ArrayDeque<Integer> same = byLength.get(open[1]);
            while (!same.isEmpty() && same.peekFirst() <= next) {
                same.pollFirst();
            }
            Integer close = same.pollFirst();
            if (close == null) {
                next++;
                continue;
            }
            int[] end = runs.get(close);
            Arrays.fill(inSpan, open[0] - from, end[0] + end[1] - from, true);
            next = close + 1;
        }
        return inSpan;
    }

    /** Every backtick run of {@code text} from {@code from} on, in order, as {start, length}. */
    private static List<int[]> backtickRuns(String text, int from) {
        List<int[]> runs = new ArrayList<>();
        int at = from;
        while (at < text.length()) {
            int end = at;
            while (end < text.length() && text.charAt(end) == '`') {
                end++;
            }
            if (end > at) {
                runs.add(new int[] {at, end - at});
            }
            at = Math.max(end, at + 1);
        }
        return runs;
    }

    /** The UTF-8 length of {@code text}. */
    public static int bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8).length;
    }

    private static String note(String lead, int left) {
        return "\n\n> **Note:** " + lead + "; " + left + " bytes were left out.";
    }

    /** The longest prefix within {@code room} bytes, moved back to a line end when one is near, never into line 1. */
    private static String kept(String body, int room) {
        int cut = prefixWithin(body, room);
        int firstLineEnd = body.indexOf('\n');
        if (firstLineEnd < 0 || firstLineEnd >= cut) {
            return body.substring(0, cut); // the first line alone is over the room: nothing else fits
        }
        int lineEnd = body.lastIndexOf('\n', cut - 1);
        if (lineEnd >= firstLineEnd && cut - lineEnd <= LINE_WINDOW) {
            cut = lineEnd;
        }
        return body.substring(0, cut);
    }

    /** The end of the longest prefix of {@code text} whose UTF-8 form fits in {@code room}; never splits a pair. */
    private static int prefixWithin(String text, int room) {
        int used = 0;
        int at = 0;
        while (at < text.length()) {
            int codePoint = text.codePointAt(at);
            int size = bytes(Character.toString(codePoint)); // the encoder's own width, so it agrees with bytes()
            if (used + size > room) {
                break;
            }
            used += size;
            at += Character.charCount(codePoint);
        }
        return at;
    }

    /**
     * {@code kept} with no code fence left open: a fence opened after the first line is dropped with what follows it,
     * one opened on the first line is closed with its own run.
     */
    private static Kept closed(String body, String kept) {
        OpenFence open = openFence(kept);
        if (open == null) {
            return new Kept(kept, "");
        }
        int firstLineEnd = body.indexOf('\n');
        if (firstLineEnd >= 0 && open.start() > firstLineEnd) {
            return new Kept(kept.substring(0, open.start()).stripTrailing(), "");
        }
        return new Kept(kept, "\n" + open.run());
    }

    /** Where the fence still open at the end of {@code text} starts, and its run; null when every fence closed. */
    static OpenFence openFence(String text) {
        OpenFence open = null;
        int lineStart = 0;
        while (lineStart <= text.length()) {
            int lineEnd = text.indexOf('\n', lineStart);
            String line = text.substring(lineStart, lineEnd < 0 ? text.length() : lineEnd);
            open = afterLine(open, line, lineStart);
            if (lineEnd < 0) {
                break;
            }
            lineStart = lineEnd + 1;
        }
        return open;
    }

    /** The fence open after {@code line}: an opener opens one, its matching closer ends it, anything else keeps it. */
    private static OpenFence afterLine(OpenFence open, String line, int lineStart) {
        // A CRLF body leaves the CR on the line; CommonMark reads it as the line's end.
        Matcher fence = FENCE.matcher(line.endsWith("\r") ? line.substring(0, line.length() - 1) : line);
        if (!fence.matches()) {
            return open;
        }
        String run = fence.group(1);
        String rest = fence.group(2);
        if (open == null) {
            // A backtick opener's info string may not hold a backtick (CommonMark): then it is not a fence.
            boolean opens = run.charAt(0) == '~' || rest.indexOf('`') < 0;
            return opens ? new OpenFence(lineStart, run) : null;
        }
        boolean closes = run.charAt(0) == open.run().charAt(0) && run.length() >= open.run().length()
                && rest.isBlank();
        return closes ? null : open;
    }

    /** A fence left open: where its opener line starts, and its run of backticks or tildes. */
    record OpenFence(int start, String run) {
    }

    /** What a clip keeps of the body, and the fence closer it adds after it (empty when none). */
    private record Kept(String prefix, String closer) {
    }
}
