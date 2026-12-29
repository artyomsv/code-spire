package dev.codespire.worker.pipeline;

import java.util.ArrayList;
import java.util.List;

/** A suggestion spanning bodies needs a fresh code fence on every page. */
final class SuggestionPages {
    private SuggestionPages() {}

    static List<String> blocks(String code, int budget) {
        List<String> blocks = new ArrayList<>();
        // Keep each fence longer than every run of backticks inside its fragment.
        int start = 0;
        while (start < code.length()) {
            int end = start;
            int ticks = 0;
            int longest = 2;
            int bytes = 0;
            while (end < code.length()) {
                int cp = code.codePointAt(end);
                ticks = cp == '`' ? ticks + 1 : 0;
                int width = cp < 128 ? 1 : cp < 2048 ? 2 : cp < 65536 ? 3 : 4;
                if (bytes + width + 2 * (Math.max(longest, ticks) + 1) + 3 > budget) break;
                bytes += width;
                longest = Math.max(longest, ticks);
                end += Character.charCount(cp);
            }
            if (end == start) throw new IllegalStateException("No room for suggestion");
            String fence = "`".repeat(longest + 1);
            blocks.add(fence + "\n" + code.substring(start, end) + "\n" + fence + "\n");
            start = end;
        }
        return blocks;
    }
}
