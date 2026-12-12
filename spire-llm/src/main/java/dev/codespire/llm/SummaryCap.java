package dev.codespire.llm;

import dev.codespire.contract.port.ForgeBodyLimit;

/**
 * The cap on the model's own summary (artyomsv/code-spire#529), applied where the answer is parsed: before any note a
 * later step adds (the not-posted findings of the scope and the round limit, the declined list), so the cap only ever
 * cuts the model's prose. It makes room for the finding lists rendered after it; a forge's own limit can still cut a
 * body whose lists alone are over it (review of PR artyomsv/code-spire#542).
 *
 * <p>The cap counts the bytes the posted body's escaping adds: each {@code <} outside code becomes {@code &lt;}.
 */
public final class SummaryCap {

    /** The most of the summary a posted body carries, in UTF-8 bytes after escaping. */
    public static final int CAP_BYTES = 20_000;
    /** The bytes escaping adds for each {@code <}: it becomes {@code &lt;}. */
    private static final int ESCAPE_GROWTH = "&lt;".length() - 1;

    private SummaryCap() {
    }

    /** {@code summary} cut so that, escaped, it fits {@link #CAP_BYTES}; unchanged when it fits; empty for none. */
    public static String capped(String summary) {
        if (summary == null) {
            return "";
        }
        if (escapedBytes(summary) <= CAP_BYTES) {
            return summary;
        }
        // The longest raw cut whose escaped form fits: an escape's growth depends on which < the cut keeps, so the
        // overage cannot simply be subtracted (review of PR artyomsv/code-spire#542).
        String best = "";
        int low = 0;
        int high = CAP_BYTES;
        while (low <= high) {
            int limit = (low + high) >>> 1;
            String cut = ForgeBodyLimit.capped(summary, limit, "summary");
            if (escapedBytes(cut) <= CAP_BYTES) {
                best = cut;
                low = limit + 1;
            } else {
                high = limit - 1;
            }
        }
        return best;
    }

    /** The UTF-8 length of {@code text} once each {@code <} is written as {@code &lt;}: never less than the escape. */
    static int escapedBytes(String text) {
        return ForgeBodyLimit.bytes(text) + ESCAPE_GROWTH * (int) text.chars().filter(c -> c == '<').count();
    }
}
