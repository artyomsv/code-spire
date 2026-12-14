package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.web.PageParams;

import java.util.Objects;

/**
 * One page of the reviews list.
 *
 * @param chip            the chosen chip, or null for All
 * @param search          a plain-text search, or null for none
 * @param includeArchived archived rows are in scope: in the page, the total, the counts and the repositories
 * @param repository      the key of the one repository in scope ({@link ReviewPage.Repository}), or null for all
 */
public record ReviewListQuery(PageParams page, ReviewChip chip, String search, boolean includeArchived,
                              String repository) {

    public ReviewListQuery {
        Objects.requireNonNull(page, "page");
        search = trimmedOrNull(search);
        repository = trimmedOrNull(repository);
    }

    private static String trimmedOrNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
