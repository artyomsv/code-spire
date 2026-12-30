package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ProviderRole;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import dev.codespire.orchestrator.review.checks.ChecksVerdict;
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

    static final int MAX_STATUS = 1_500;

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

    /** Null defers the decision. A conflict can prevent pending checks from ever starting. */
    Evidence evidence(WorkItemEvent item, ChecksVerdict verdict) {
        if (!verdict.pullRequestOpen()) return null;
        if (verdict.needsBase() && (verdict.merge() == null || !verdict.merge().repairable())) return null;
        boolean conflict = verdict.conflicting() && verdict.kind() != ChecksVerdict.Kind.GREEN;
        if (verdict.kind() == ChecksVerdict.Kind.RED || conflict && !verdict.red().isEmpty())
            return read(item, verdict.red(), verdict.counts() == null ? null : verdict.counts().scope());
        return conflict || verdict.lasting() ? new Evidence(Outcome.INSUFFICIENT) : null;
    }

    /** Only jobs can supply diagnostics or run again, even if a status happens to carry handles. */
    static List<FailedCheck> jobs(List<FailedCheck> red) {
        return red.stream().filter(check -> !check.commitStatus()).toList();
    }

    /** Mask credentials before normalizing the line and scrub the resulting diagnostic before cutting it. */
    static String description(FailedCheck check, SecretScrub scrub) {
        if (!check.describedStatus()) return null;
        String text = CheckDiagnostics.clean(scrub, scrub.clean(check.title()));
        if (text.isBlank()) return null;
        int end = Math.min(MAX_STATUS, text.length());
        if (Character.isHighSurrogate(text.charAt(end - 1))) end--;
        return end == 0 ? null : text.substring(0, end);
    }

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
