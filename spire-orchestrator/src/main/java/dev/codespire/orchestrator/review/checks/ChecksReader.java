package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.ReviewChecks;
import dev.codespire.contract.port.PullRequestLander.ReviewRead;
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
 * reduced by {@code GitHubCheckReduction}, in the repository's checks setting (V151). The reviewer's token is never
 * asked to merge. A forge without that reader
 * (GitLab, Bitbucket) has no check read, so its reviews start at once.
 */
@ApplicationScoped
public class ChecksReader {

    /** A wait began, so the forge had a check read then: the reviewer account is gone or switched off since. */
    public static final String NO_READER = "no usable reviewer account";
    private static final Logger LOG = Logger.getLogger(ChecksReader.class);

    @Inject
    ReviewProviderResolver providers;

    @Inject
    ProviderClients clients;

    /** Which checks the repository waits for, read on every read. */
    @Inject
    StartReviewSetting setting;

    /** Whether this review's forge can report its checks; false starts the review at once. */
    public boolean available(String reviewId) {
        return reader(reviewId).map(PullRequestLander::available).orElse(false);
    }

    /** One read of the wait's head; {@link ChecksVerdict#unreadable} when the forge or the account cannot answer. */
    public ChecksVerdict read(ChecksWait wait) {
        Optional<PullRequestLander> reader = reader(wait.reviewId()).filter(PullRequestLander::available);
        if (reader.isEmpty()) return ChecksVerdict.refused(NO_READER);
        ReviewIds.Parsed review = ReviewIds.parse(wait.reviewId());
        try {
            return verdictInCurrentScope(reader.orElseThrow(), review, wait);
        } catch (RuntimeException unreadable) {
            // The reason only, never the exception: a forge error carries up to 500 characters of its authenticated
            // response, which may name the account (an access proxy's error page), and this read repeats every sweep.
            String reason = reasonOf(unreadable);
            LOG.warnf("review %s: the checks on %s could not be read (%s); the wait goes on", wait.reviewId(),
                    wait.head(), reason);
            return lasting(unreadable) ? ChecksVerdict.refused(reason) : ChecksVerdict.unreadable(reason);
        }
    }

    /**
     * The checks in the repository's setting as it is once the forge has answered: a save that lands during the read
     * is read again in the new setting (review of PR artyomsv/code-spire#630). The verdict carries the setting it was
     * read in, and its outcome is claimed only while the repository still has it ({@link ChecksWaitStore#claim}).
     */
    private ChecksVerdict verdictInCurrentScope(PullRequestLander lander, ReviewIds.Parsed review, ChecksWait wait) {
        CheckScope asked = setting.checkScope(wait.repositoryId());
        ReviewChecks read = lander.readForReview(new ReviewRead(review.repo(), review.prId(), wait.head(), asked));
        CheckScope now = setting.checkScope(wait.repositoryId());
        if (now != asked) {
            asked = now;
            read = lander.readForReview(new ReviewRead(review.repo(), review.prId(), wait.head(), now));
        }
        return ChecksVerdict.of(read, wait.head()).askedIn(asked);
    }

    /** The forge's own reason when one is in the cause chain (an HTTP status, as a rule), else the failure's type. */
    public static String reasonOf(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ScmApiException api) return api.reason();
        }
        return failure.getClass().getSimpleName();
    }

    /** Whether the forge refused the read because its account has made too many requests. */
    public static boolean rateLimited(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ScmApiException api) return api.isRateLimited();
        }
        return false;
    }

    /** Whether the forge refused the read for good ({@link ScmApiException#isLastingRefusal}), not for a moment. */
    private static boolean lasting(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ScmApiException api) return api.isLastingRefusal();
        }
        return false;
    }

    private Optional<PullRequestLander> reader(String reviewId) {
        return providers.resolveForReview(reviewId).map(clients::pullRequestReader);
    }
}
