package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.scm.ScmApiException;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import dev.codespire.orchestrator.settings.CheckLogLimit;
import dev.codespire.secrets.SecretScrub;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.List;
import org.jboss.logging.Logger;

/** Read before taking the decision locks. The caller must revalidate the observed item and skipped run. */
@ApplicationScoped
public class WorkReviewChecks {
    private static final Logger LOG = Logger.getLogger(WorkReviewChecks.class);
    private static final Duration BUDGET = Duration.ofSeconds(20);

    enum Outcome {
        READY,
        /** A check could not be read, or the failed checks are not a set one repair can take. */
        INSUFFICIENT,
        /** Every log and annotation was read, and none names a file with a line, or a test. */
        UNLOCATED,
        /** The forge refused a rerun before repair diagnostics. */
        RERUN_REFUSED,
        /** The checks pass now and no review started: the restart of skipped reviews is off, or something else refuses it. */
        NOT_RESTARTED
    }

    /** Numbered, classified targets may also accompany a hand-off. Only READY authorizes a checks repair. */
    record Evidence(Outcome outcome, List<WorkReviewFixPrompt.Target> targets, CheckLogNotice logs, boolean retryable) {
        Evidence(Outcome outcome, List<WorkReviewFixPrompt.Target> targets, CheckLogNotice logs) {
            this(outcome, targets, logs, false);
        }
        static Evidence measured(Outcome outcome, List<WorkReviewFixPrompt.Target> targets, CheckLogNotice notice) {
            if (!WorkReviewCheckRead.fits(targets)) return new Evidence(Outcome.INSUFFICIENT, List.of(), notice);
            return new Evidence(outcome, List.copyOf(targets), notice);
        }

        Evidence retryLater() { return new Evidence(outcome, targets, logs, true); }
        Evidence(Outcome outcome, List<WorkReviewFixPrompt.Target> targets) { this(outcome, targets, null); }
        Evidence(Outcome outcome) { this(outcome, List.of()); }
    }

    static boolean readable(List<FailedCheck> failed) {
        return !failed.isEmpty() && failed.size() < dev.codespire.contract.port.PullRequestLander.MAX_FAILED_CHECKS
                && failed.stream().allMatch(check -> !check.name().isBlank() && !check.conclusion().isBlank()
                        && !"completed".equals(check.conclusion()));
    }

    static boolean transientFailure(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof ScmApiException api) return api.isRateLimited() || api.status() >= 500 || api.status() == 408;
            if (cause instanceof UncheckedIOException || cause instanceof java.io.IOException) return true;
        }
        return false;
    }

    @Inject WorkSourceRegistry sources;
    @Inject RepositoryAccounts accounts;
    @Inject ProviderClients clients;
    @Inject CheckLogLimit logLimit;

    /** @param red the checks that hold the review, as the review gate read them
     * @param scope the actual counted set, which can be ALL even when REQUIRED was requested */
    Evidence read(WorkItemEvent item, List<FailedCheck> red, CheckScope scope) {
        try {
            var source = sources.get(item.sourceId()).orElseThrow();
            if (!item.repositoryId().equals(source.repositoryId())) return new Evidence(Outcome.INSUFFICIENT);
            var reviewer = accounts.resolve(item.repositoryId(), ProviderRole.REVIEWER).orElseThrow();
            var scrub = SecretScrub.of(List.of(new SecretScrub.Credential(reviewer.authUsername(), reviewer.secret())));
            return WorkReviewCheckRead.read(clients.diffSource(reviewer),
                    new WorkReviewCheckRead.Ask(source.repository(), item.progress().execution().head(), red, scrub, BUDGET,
                            logLimit.current(), scope));
        } catch (RuntimeException unavailable) {
            // The type only: a forge error can quote its response.
            LOG.warnf("work item %s: the failed checks could not be read (%s)", item.workItemId(), unavailable.getClass().getSimpleName());
            Evidence missing = new Evidence(Outcome.INSUFFICIENT);
            return transientFailure(unavailable) ? missing.retryLater() : missing;
        }
    }
}
