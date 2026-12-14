package dev.codespire.orchestrator.readmodel;

import java.util.List;
import java.util.Map;

/**
 * One page of the reviews list, with the figures that cover every row in scope.
 *
 * @param total  the reviews the chip and the search select
 * @param counts reviews per chip id, and {@code all}, whatever the chip and the search
 * @param repositories the repositories the list can be narrowed to, whatever the one chosen now
 */
public record ReviewPage(List<ReviewSummary> items, long total, int offset, int limit, Map<String, Long> counts,
                         List<Repository> repositories) {

    public ReviewPage {
        items = List.copyOf(items);
        counts = Map.copyOf(counts);
        repositories = List.copyOf(repositories);
    }

    /**
     * A repository with a review in the list's scope.
     *
     * @param key what a request names it by ({@code ?repo=}): {@code provider:workspace/slug}
     */
    public record Repository(String key, String providerType, String workspace, String slug) {
    }
}
