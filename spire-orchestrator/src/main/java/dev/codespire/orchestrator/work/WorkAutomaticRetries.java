package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.work.WorkAutomaticRetry;
import dev.codespire.contract.work.WorkAutomaticRetry.Change;
import dev.codespire.contract.work.WorkAutomaticRetry.Ended;
import dev.codespire.contract.work.WorkAutomaticRetry.Kind;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.review.checks.ChecksReader;
import dev.codespire.orchestrator.review.checks.ChecksVerdict;
import dev.codespire.orchestrator.review.checks.ChecksWait;
import dev.codespire.orchestrator.work.WorkAutomaticRetryStart.NotStarted;
import dev.codespire.orchestrator.work.WorkAutomaticRetryStart.Seen;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/**
 * A work item that waits for a person goes on by itself, once for each head, when something that matters has changed
 * (artyomsv/code-spire#754). {@link WorkPullRequestWatch} asks for each pull request that it read anyway. What costs a
 * request comes last here, and what it finds is decided again under the locks ({@link WorkAutomaticRetryStart}).
 */
@ApplicationScoped
class WorkAutomaticRetries {
    private static final Logger LOG = Logger.getLogger(WorkAutomaticRetries.class);
    /** The ending that allows the most. A state that allows nothing even then is left without a query. */
    private static final Ended BEST_ENDING = new Ended("publication_failed", false, false);

    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkReviewStatusReader statuses;
    @Inject WorkReview reviews;
    @Inject WorkAutomaticRetryFacts retryFacts;
    @Inject WorkPolicyRegistry policies;
    @Inject WorkBaseMove baseMove;
    @Inject WorkLandReads reads;
    @Inject WorkLandTargets landTargets;
    @Inject WorkItemTransitions transitions;
    @Inject WorkReviewFixModel models;
    @Inject WorkAutomaticRetryMemory memory;
    @Inject WorkAutomaticRetryStart start;
    @Inject ChecksReader gate;
    @Inject WorkReviewChecks checks;

    /** @param pullRequest the item's open pull request, as the forge reported it just now */
    void consider(WorkItemEvent item, LandState pullRequest) {
        if (WorkAutomaticRetry.allowed(item, BEST_ENDING).isEmpty()) return;
        if (WorkAutomaticRetry.landGate(item) && (pullRequest.checks() == null
                || pullRequest.checks().failed().stream().noneMatch(FailedCheck::describedStatus))) return;
        Seen seen = look(item, pullRequest).orElse(null);
        if (seen == null) return;
        WorkAutomaticRetryMemory.Facts facts = new WorkAutomaticRetryMemory.Facts(seen.revision(), seen.change(), pullRequest.headSha(),
                pullRequest.baseSha(), pullRequest.mergeableState(), policies.get(item.repositoryId()).revision());
        if (memory.waits(item.workItemId(), facts)) return;
        try {
            // First what the change is worth: a limit is no reason to take the item from what it still waits for.
            if (seen.change().kind() == Kind.REPAIR && seen.change() != Change.LAND_STATUS && !baseMoveMatters(seen)) return;
            if (WorkAutomaticRetryStart.limitReached(seen) == null) attempt(seen);
            else if (seen.change() != Change.LAND_STATUS) readAgain(seen).ifPresent(now -> log(now, start.handOver(now)));
        } catch (NotStarted reason) {
            memory.missed(item.workItemId(), facts);
            LOG.infof("Work item %s: %s, but the automatic try cannot start (%s); it is looked at again in %d minutes",
                    item.workItemId(), seen.change().reason(), reason.getMessage(), WorkAutomaticRetryMemory.ASK_AGAIN_AFTER.toMinutes());
        }
    }

    /** What changed for the item, from this service's own rows and the read that was made. Empty for most passes. */
    private Optional<Seen> look(WorkItemEvent item, LandState pullRequest) {
        List<WorkItemEvent> history = WorkItemTransitions.facts(store.history(item.workItemId()));
        // It moved since the pull request was read, so the two do not belong together.
        if (!item.equals(history.getLast())) return Optional.empty();
        WorkReviewStatusReader.Observation review = statuses.now(item);
        if (review.review() == null) return Optional.empty();
        WorkAutomaticRetryFacts.Facts facts = facts(history, review);
        if (facts.busy() || facts.kinds().isEmpty()) return Optional.empty();
        WorkReview.Posted posted = (WorkAutomaticRetry.landGate(item) || facts.kinds().contains(Kind.CONTINUE)) && review.reason() == null
                ? reviews.result(item, review).orElse(null) : null;
        WorkAutomaticRetryLook look = new WorkAutomaticRetryLook(pullRequest, review, posted);
        return look.change(item, facts).map(change -> new Seen(history.size(), item, look, facts.mergedBases(), change));
    }

    private WorkAutomaticRetryFacts.Facts facts(List<WorkItemEvent> history, WorkReviewStatusReader.Observation review) {
        try (Connection c = dataSource.getConnection()) {
            return retryFacts.of(c, history, review);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private void attempt(Seen seen) {
        WorkItemEvent item = seen.item();
        boolean atGate = seen.change() == Change.LAND_STATUS;
        WorkItemTransitions.Observation authority = atGate ? transitions.observe(item) : transitions.observe(item.sourceId(), item.issue());
        if (authority.evidence().failure() != null) throw new NotStarted(authority.evidence().failure());
        if (seen.change() == Change.LAND_CLEAR) requireLandable(item);
        WorkAutomaticRetryStart.Status status = atGate ? status(seen) : null;
        if (atGate && status == null) return;
        boolean sameModel = seen.change().kind() == Kind.REPAIR && models.sameModel(item);
        Seen now = readAgain(seen).orElse(null);
        if (now == null) return;
        WorkItemTransitions.Outcome outcome = start.start(new WorkAutomaticRetryStart.Try(now, authority, sameModel, status));
        if (outcome != null) memory.started(item.workItemId());
        log(seen, outcome);
    }

    /** The watch sees all checks. Only failures counted by the review gate may supply repair targets. */
    private WorkAutomaticRetryStart.Status status(Seen seen) {
        WorkItemEvent item = seen.item();
        LandState pr = seen.look().pullRequest();
        ChecksWait.Run run = new ChecksWait.Run(seen.reviewId(), pr.headSha(), seen.look().review().round());
        ChecksVerdict verdict = gate.read(ChecksWait.admitted(run, item.repositoryId()));
        List<FailedCheck> described = verdict.red().stream().filter(FailedCheck::describedStatus).toList();
        if (verdict.asked() == null || !verdict.pullRequestOpen() || verdict.merge() == null
                || !verdict.merge().equals(ChecksVerdict.of(pr, pr.headSha()).merge())
                || described.isEmpty() || !pr.checks().failed().containsAll(described)) return null;
        WorkReviewChecks.Evidence evidence = checks.evidence(item, verdict);
        if (evidence == null || evidence.outcome() != WorkReviewChecks.Outcome.READY
                || evidence.targets().stream().noneMatch(t -> WorkReviewFixPrompt.isStatus(t) && WorkReviewFixPrompt.hasEvidence(t)))
            return null;
        return new WorkAutomaticRetryStart.Status(evidence, verdict.asked());
    }

    /**
     * The same try with the pull request as it is now: a person may have made it a draft since the watch read it, and no
     * lock of this service sees that. Empty when its base moved too, so the next pass looks again.
     */
    private Optional<Seen> readAgain(Seen seen) {
        WorkItemEvent item = seen.item();
        LandState pullRequest = reads.readPullRequest(item, item.progress().execution().pullRequest().number());
        if (pullRequest == null) throw new NotStarted("pull_request_unreadable");
        WorkAutomaticRetryLook look = seen.look();
        if (!Objects.equals(pullRequest.baseSha(), look.pullRequest().baseSha())) return Optional.empty();
        WorkAutomaticRetryLook current = new WorkAutomaticRetryLook(pullRequest, look.review(), look.posted());
        if (seen.change() == Change.LAND_STATUS && (!current.holds(item.progress().execution().head())
                || !Objects.equals(pullRequest.baseBranch(), look.pullRequest().baseBranch())
                || !Objects.equals(pullRequest.checks(), look.pullRequest().checks())
                || !Objects.equals(pullRequest.mergeableState(), look.pullRequest().mergeableState()))) return Optional.empty();
        return Optional.of(new Seen(seen.revision(), item, current, seen.mergedBases(), seen.change()));
    }

    /**
     * A gate whose approval can only fail would use up the head's one try. Asks what the land sweep asks after the approval,
     * with the same account and method.
     */
    private void requireLandable(WorkItemEvent item) {
        WorkLandTarget target = landTargets.of(item);
        if (target == null) throw new NotStarted("land_account_unavailable");
        PullRequestLander.AllowedMethods methods;
        try {
            methods = target.lander().allowedMethods(target.repo());
        } catch (RuntimeException unread) {
            LOG.warnf("Work item %s: the merge methods of its repository could not be read (%s)", item.workItemId(), WorkLandTarget.cause(unread));
            throw new NotStarted("land_read_failed");
        }
        if (methods.checked() && !methods.allowed().contains(target.method())) throw new NotStarted("land_merge_method_not_allowed");
    }

    /** After a merge that failed, only a move of the base that touches the pull request is worth another build. */
    private boolean baseMoveMatters(Seen seen) {
        for (String merged : seen.mergedBases()) if (!touches(seen, merged)) return false;
        return true;
    }

    private boolean touches(Seen seen, String merged) {
        String id = seen.item().workItemId();
        LandState pullRequest = seen.look().pullRequest();
        WorkBaseMove.Move move = new WorkBaseMove.Move(merged, pullRequest.baseSha(), pullRequest.headSha());
        Optional<Boolean> known = memory.touched(id, move);
        if (known.isPresent()) return known.orElseThrow();
        try {
            boolean isTouched = baseMove.touches(seen.item(), merged, move.tip());
            memory.touched(id, move, isTouched);
            return isTouched;
        } catch (RuntimeException unread) {
            // Each forge client has its own exceptions, and none of them is an answer.
            LOG.warnf("Work item %s: what the base branch changed since %s could not be read (%s)", id, merged, WorkLandTarget.cause(unread));
            throw new NotStarted("base_files_unreadable");
        }
    }

    /** @param outcome null when the item or its review changed since the look; the next pass looks again */
    private static void log(Seen seen, WorkItemTransitions.Outcome outcome) {
        if (outcome == null) return;
        LOG.infof("Work item %s: %s at head %s, found without a person; it now stands at %s", seen.item().workItemId(), seen.change().reason(),
                seen.look().pullRequest().headSha(), outcome.reason());
    }
}
