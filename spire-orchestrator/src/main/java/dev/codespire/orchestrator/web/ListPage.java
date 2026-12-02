package dev.codespire.orchestrator.web;

import java.util.List;
import java.util.Map;

/**
 * One page of a dashboard list.
 *
 * @param total  the rows the filter and the search select, on every page together
 * @param counts rows per filter value over everything in scope, whatever the filter and the search, so a filter can
 *               say how many rows it holds before it is chosen
 */
public record ListPage<T>(List<T> items, long total, int offset, int limit, Map<String, Long> counts) {

    public ListPage {
        items = List.copyOf(items);
        counts = Map.copyOf(counts);
    }
}
