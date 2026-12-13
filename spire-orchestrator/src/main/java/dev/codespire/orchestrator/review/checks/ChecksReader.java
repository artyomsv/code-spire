package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.scm.ScmApiException;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ReviewProviderResolver;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.Optional;

/**
 * Reads a waiting head's checks through the review's REVIEWER account, with the land path's read-only pull request
 * reader ({@link ProviderClients#pullRequestReader}): the pull request's head plus its commit statuses and check runs,
 * reduced by {@code GitHubCheckReduction}. The reviewer's token is never asked to merge. A forge without that reader
 * (GitLab, Bitbucket) has no check read, so its reviews start at once.
 */
@ApplicationScoped
public class ChecksReader {

    private static final Logger LOG = Logger.getLogger(ChecksReader.class);

    @Inject
    ReviewProviderResolver providers;

    @Inject
    ProviderClients clients;

    /** Whether this review's forge can report its checks; false starts the review at once. */
    public boolean available(String reviewId) {
        return reader(reviewId).map(PullRequestLander::available).orElse(false);
    }

    /** One read of the wait's head; {@link ChecksVerdict#unreadable} when the forge or the account cannot answer. */
    public ChecksVerdict read(ChecksWait wait) {
        Optional<PullRequestLander> reader = reader(wait.reviewId()).filter(PullRequestLander::available);
        if (reader.isEmpty()) return ChecksVerdict.unreadable("no check read for this forge");
        ReviewIds.Parsed review = ReviewIds.parse(wait.reviewId());
        try {
            PullRequestLander lander = reader.orElseThrow();
            // The checks the forge marks required first: when there are any, nothing else about the checks is read,
            // so a failing read of an optional check (its annotations, its workflow) never holds the wait.
            CheckSummary required = lander.requiredChecks(review.repo(), review.prId(), wait.head());
            if (required != null) {
                return ChecksVerdict.of(lander.readState(review.repo(), review.prId()), required, wait.head());
            }
            return ChecksVerdict.of(lander.read(review.repo(), review.prId()), wait.head());
        } catch (RuntimeException unreadable) {
            // The reason only, never the exception: a forge error carries up to 500 characters of its authenticated
            // response, which may name the account (an access proxy's error page), and this read repeats every sweep.
            String reason = reasonOf(unreadable);
            LOG.warnf("review %s: the checks on %s could not be read (%s); the wait goes on", wait.reviewId(),
                    wait.head(), reason);
            return ChecksVerdict.unreadable(reason);
        }
    }

    /** The forge's HTTP status when one is in the cause chain, else the failure's type. */
    static String reasonOf(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ScmApiException api) return "HTTP " + api.status();
        }
        return failure.getClass().getSimpleName();
    }

    private Optional<PullRequestLander> reader(String reviewId) {
        return providers.resolveForReview(reviewId).map(clients::pullRequestReader);
    }
}
