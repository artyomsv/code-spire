package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.web.PageParams;

import java.util.Objects;

/**
 * One page of the reviews list.
 *
 * @param chip            the chosen chip, or null for All
 * @param search          a plain-text search, or null for none
 * @param includeArchived archived rows are in scope: in the page, the total, the counts and the repositories
 * @param pullRequests    which live reviews are in scope, by the state of their pull request
 * @param repository      the key of the one repository in scope ({@link ReviewPage.Repository}), or null for all
 */
public record ReviewListQuery(PageParams page, ReviewChip chip, String search, boolean includeArchived,
                              PullRequests pullRequests, String repository) {

    /** Narrows live reviews only: an archived one that {@code includeArchived} adds is in scope whatever its state. */
    public enum PullRequests {
        ANY_STATE,
        /** A draft is open. */
        OPEN
    }

    public ReviewListQuery {
        Objects.requireNonNull(page, "page");
        Objects.requireNonNull(pullRequests, "pullRequests");
        search = trimmedOrNull(search);
        repository = trimmedOrNull(repository);
    }

    private static String trimmedOrNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
