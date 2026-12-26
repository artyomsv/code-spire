package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.work.WorkAutomaticRetry;
import dev.codespire.contract.work.WorkAutomaticRetry.Ended;
import dev.codespire.contract.work.WorkAutomaticRetry.Kind;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.work.WorkAutomaticRetryStart.NotStarted;
import dev.codespire.orchestrator.work.WorkAutomaticRetryStart.Seen;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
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
    @Inject WorkItemTransitions transitions;
    @Inject WorkReviewFixModel models;
    @Inject WorkAutomaticRetryMemory memory;
    @Inject WorkAutomaticRetryStart start;

    /** @param pullRequest the item's open pull request, as the forge reported it just now */
    void consider(WorkItemEvent item, LandState pullRequest) {
        if (WorkAutomaticRetry.allowed(item, BEST_ENDING).isEmpty()) return;
        Seen seen = look(item, pullRequest).orElse(null);
        if (seen == null) return;
        if (WorkAutomaticRetryStart.limitReached(seen) != null) {
            log(seen, start.handOver(seen));
            return;
        }
        WorkAutomaticRetryMemory.Facts facts = new WorkAutomaticRetryMemory.Facts(seen.revision(), seen.change(), pullRequest.headSha(),
                pullRequest.baseSha(), pullRequest.mergeableState(), policies.get(item.repositoryId()).revision());
        if (memory.waits(item.workItemId(), facts)) return;
        try {
            attempt(seen);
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
        WorkReview.Posted posted = facts.kinds().contains(Kind.CONTINUE) && review.reason() == null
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
        boolean repairs = seen.change().kind() == Kind.REPAIR;
        if (repairs && !baseMoveMatters(seen)) return;
        WorkItemTransitions.Observation authority = transitions.observe(item.sourceId(), item.issue());
        if (authority.evidence().failure() != null) throw new NotStarted(authority.evidence().failure());
        WorkItemTransitions.Outcome outcome = start.start(
                new WorkAutomaticRetryStart.Try(seen, authority, repairs && models.sameModel(item)));
        if (outcome != null) memory.started(item.workItemId());
        log(seen, outcome);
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
            LOG.warnf(unread, "Work item %s: what the base branch changed since %s could not be read", id, merged);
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
