package dev.codespire.orchestrator.readmodel;

import java.util.List;
import java.util.Map;

/**
 * One page of the reviews list, with the figures that cover every row in scope.
 *
 * @param total  the reviews the chip and the search select
 * @param counts reviews per chip id, and {@code all}, whatever the chip and the search
 * @param tiles  the summary tiles over the same scope as {@code counts}
 */
public record ReviewPage(List<ReviewSummary> items, long total, int offset, int limit, Map<String, Long> counts,
                         Tiles tiles) {

    public ReviewPage {
        items = List.copyOf(items);
        counts = Map.copyOf(counts);
    }

    /**
     * @param inFlight       reviews running now (status {@code reviewing})
     * @param completedToday completed reviews last changed since the start of the viewer's day
     * @param needsAttention reviews under the Needs attention chip
     */
    public record Tiles(long inFlight, long completedToday, long needsAttention) {
    }
}
