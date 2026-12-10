package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.scm.Author;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.provider.ReviewProviderResolver;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Whose skipped pull request a green re-run may review again: the selected reviewer's allowlist as it is now, matched
 * on the stored stable id and never the handle, or the repository's factory account. The stored author's read is
 * PullRequestAuthorsStoreTest; every other read is faked here, and the real ones open a database.
 */
class PullRequestAuthorsTest {

    private static final String REVIEW_ID = "github:TEST-owner/TEST-repo#7";
    private static final UUID REPOSITORY_ID = UUID.randomUUID();
    private static final String AUTHOR_ID = "TEST-id-41";
    private static final String HANDLE = "TEST-handle";
    private static final String BOT_ID = "TEST-factory-id";

    private List<String> allowlist = List.of();
    private Author stored = new Author(AUTHOR_ID, HANDLE, null, null);
    private boolean reviewerSelected = true;

    @Test
    void anEmptyAllowlistAdmitsEveryone() {
        assertTrue(authors().admitsStoredAuthor(REVIEW_ID));
    }

    @Test
    void theAllowlistIsMatchedOnTheStoredIdNotTheHandle() {
        allowlist = List.of(AUTHOR_ID);
        assertTrue(authors().admitsStoredAuthor(REVIEW_ID));
        allowlist = List.of(HANDLE);
        assertFalse(authors().admitsStoredAuthor(REVIEW_ID), "a handle in the allowlist is not the author's id");
    }

    /** The allowlist changed since the skip: the author it no longer names is not reviewed again. */
    @Test
    void anAuthorTheAllowlistNoLongerNamesIsRefused() {
        allowlist = List.of("TEST-id-other");
        assertFalse(authors().admitsStoredAuthor(REVIEW_ID));
    }

    @Test
    void theRepositorysFactoryAccountIsAdmittedOutsideTheAllowlist() {
        allowlist = List.of("TEST-id-other");
        stored = new Author(BOT_ID, "TEST-factory", null, null);
        assertTrue(authors().admitsStoredAuthor(REVIEW_ID));
    }

    @Test
    void noStoredAuthorIsRefusedByAnAllowlist() {
        allowlist = List.of(AUTHOR_ID);
        stored = null;
        assertFalse(authors().admitsStoredAuthor(REVIEW_ID));
    }

    @Test
    void noSelectedReviewerRefusesTheRevival() {
        reviewerSelected = false;
        assertFalse(authors().admitsStoredAuthor(REVIEW_ID));
    }

    private PullRequestAuthors authors() {
        PullRequestAuthors authors = new PullRequestAuthors() {
            @Override
            Author storedAuthor(String reviewId) {
                return stored;
            }
        };
        authors.reviewProviders = new ReviewProviderResolver() {
            @Override
            public Optional<ScmProvider> resolveForReview(String reviewId) {
                return reviewerSelected ? Optional.of(provider("reviewer", null, allowlist, ProviderRole.REVIEWER))
                        : Optional.empty();
            }
        };
        authors.repositoryAccounts = new RepositoryAccounts() {
            @Override
            public Optional<ScmProvider> resolve(UUID repositoryId, ProviderRole role) {
                boolean factory = role == ProviderRole.FACTORY && REPOSITORY_ID.equals(repositoryId);
                return factory ? Optional.of(provider("factory", BOT_ID, List.of(), ProviderRole.FACTORY))
                        : Optional.empty();
            }
        };
        authors.projection = new ReviewProjection() {
            @Override
            public Optional<UUID> repositoryIdOf(String reviewId) {
                return Optional.of(REPOSITORY_ID);
            }
        };
        return authors;
    }

    private static ScmProvider provider(String name, String botAccountId, List<String> authors, ProviderRole role) {
        return new ScmProvider(UUID.randomUUID(), name, "github", "https://api.github.com", "bearer", null,
                "TEST-secret", botAccountId, true, authors, null, null, role);
    }
}
