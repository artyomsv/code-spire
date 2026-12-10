package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.scm.Author;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.provider.ReviewProviderResolver;
import dev.codespire.orchestrator.provider.ScmProvider;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Whose pull requests are reviewed automatically: the selected reviewer's author allowlist, and the repository's own
 * factory account. {@link IntegrationSaga} applies it to a pull request event; a review started with no event (a
 * skipped head revived when its checks pass) applies it to the author stored on the review, so a change to the
 * allowlist or the selected reviewer since the skip is honoured.
 */
@ApplicationScoped
public class PullRequestAuthors {

    @Inject
    ReviewProviderResolver reviewProviders;

    @Inject
    RepositoryAccounts repositoryAccounts;

    @Inject
    ReviewProjection projection;

    @Inject
    DataSource dataSource;

    /** An empty provider allowlist reviews everyone; else match only the stable account id. */
    public static boolean allowlisted(List<String> allowlist, Author author) {
        if (allowlist == null || allowlist.isEmpty()) return true;
        if (author == null) return false;
        return allowlist.stream().anyMatch(a -> a.equalsIgnoreCase(author.providerUserId()));
    }

    /** Whether {@code author} is the repository's own factory account, whose pull requests are always reviewed. */
    public static boolean openedByFactory(RepositoryAccounts accounts, UUID repositoryId, Author author) {
        if (author == null || author.providerUserId() == null || author.providerUserId().isBlank()) return false;
        return accounts.resolve(repositoryId, ProviderRole.FACTORY)
                .map(ScmProvider::botAccountId).filter(author.providerUserId()::equals).isPresent();
    }

    /** Whether the review's stored author would be admitted now; false when no reviewer resolves for it. */
    public boolean admitsStoredAuthor(String reviewId) {
        Optional<ScmProvider> provider = reviewProviders.resolveForReview(reviewId);
        if (provider.isEmpty()) return false;
        Author author = storedAuthor(reviewId);
        return allowlisted(provider.orElseThrow().authors(), author) || projection.repositoryIdOf(reviewId)
                .map(id -> openedByFactory(repositoryAccounts, id, author)).orElse(false);
    }

    /** The stable id the review row holds for its author, or null when none is stored; the email is never stored. */
    Author storedAuthor(String reviewId) {
        try (Connection connection = dataSource.getConnection(); PreparedStatement statement = connection.prepareStatement(
                "SELECT author_id, author FROM review_status WHERE review_id = ?")) {
            statement.setString(1, reviewId);
            try (ResultSet rows = statement.executeQuery()) {
                if (!rows.next()) return null;
                String providerUserId = rows.getString(1);
                if (providerUserId == null || providerUserId.isBlank()) return null;
                return new Author(providerUserId, rows.getString(2), null, null);
            }
        } catch (SQLException failure) {
            throw new IllegalStateException("The author of review " + reviewId + " could not be read", failure);
        }
    }
}
