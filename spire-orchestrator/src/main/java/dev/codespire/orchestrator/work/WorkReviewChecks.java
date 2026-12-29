package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import dev.codespire.orchestrator.settings.CheckLogLimit;
import dev.codespire.secrets.SecretScrub;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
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
        /** As one of the two above, and the forge refused to run the checks again. */
        RERUN_REFUSED,
        /** The checks pass now and no review started: the restart of skipped reviews is off, or something else refuses it. */
        NOT_RESTARTED
    }
    /** @param logs how the fetched logs compare with the CI log limit, whatever the outcome; null when that is not known */
    record Evidence(Outcome outcome, List<WorkReviewFixPrompt.Target> targets, CheckLogNotice logs) {
        Evidence(Outcome outcome, List<WorkReviewFixPrompt.Target> targets) { this(outcome, targets, null); }
        Evidence(Outcome outcome) { this(outcome, List.of()); }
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
            return new Evidence(Outcome.INSUFFICIENT);
        }
    }
}
