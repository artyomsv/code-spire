package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.web.PageParams;

import java.time.Instant;
import java.util.Objects;

/**
 * One page of the reviews list.
 *
 * @param chip            the chosen chip, or null for All
 * @param search          a plain-text search, or null for none
 * @param includeArchived archived rows are in scope: in the page, the total, the counts and the tiles
 * @param todayFrom       the start of the viewer's day, for the "completed today" tile
 */
public record ReviewListQuery(PageParams page, ReviewChip chip, String search, boolean includeArchived,
                              Instant todayFrom) {

    public ReviewListQuery {
        Objects.requireNonNull(page, "page");
        Objects.requireNonNull(todayFrom, "todayFrom");
        search = search == null || search.isBlank() ? null : search.trim();
    }
}
