package dev.codespire.orchestrator.provider;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.port.ReviewThreads;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.usage.ForgeApiMeters;
import dev.codespire.scm.github.GitHubClient;
import dev.codespire.scm.github.GitHubConfig;
import dev.codespire.scm.github.GitHubReviewThreads;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.Optional;

/**
 * Builds the client that answers and resolves the review threads a land approval listed (artyomsv/code-spire#655). Only
 * the REVIEWER account may hold it. The review reads a thread that somebody else with push access resolved as a decline
 * of its finding, and the factory account has that access; the reviewer's own resolve never is one.
 */
@ApplicationScoped
public class ReviewThreadClients {

    @Inject
    ObjectMapper mapper;

    @Inject
    ForgeApiMeters meters = ForgeApiMeters.NONE;

    /** @return the threads of one pull request; empty on a forge that cannot land, where nothing asks for them */
    public Optional<ReviewThreads> of(ScmProvider provider, RepoRef repo, long pullRequest) {
        if (provider.role() != ProviderRole.REVIEWER) {
            throw new IllegalArgumentException("a review thread is answered by the REVIEWER account; "
                    + "this was handed the " + provider.role() + " provider " + provider.id());
        }
        return switch (provider.type()) {
            case "github" -> Optional.of(new GitHubReviewThreads(new GitHubClient(
                    // No webhook is verified here, so its secret is a placeholder, as in ProviderClients.
                    new GitHubConfig(provider.baseUrl(), provider.secret(), "unused-read-only"), mapper,
                    meters.scm(provider.baseUrl(), provider.botAccountId())), repo, pullRequest));
            default -> Optional.empty();
        };
    }
}
