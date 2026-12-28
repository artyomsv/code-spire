package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.FindingsVerified;
import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.orchestrator.view.TimelineBroadcaster;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * A review answer of an earlier run on the same head. A Re-run keeps the commit, so the stale-run guard, which compares
 * commits, lets it through: it would be filed and posted as the new run's answer, and the new run's own answer would
 * follow it. It is charged before this is asked, and it changes nothing else. An answer that names no run (an older
 * worker) keeps the behaviour before the run was on the wire.
 *
 * <p>The check and everything an accepted answer does happen under the review's {@link ReviewRoundLock}, which a forced
 * re-run holds while it starts its round: the re-run is either seen here or starts after the answer's work is done. The
 * step runs on other connections and must not take that lock itself.
 *
 * <p>The current run is the round of the loaded history, as {@link AgentResults} reads it, never the ledger's count: a
 * failed count answers "unknown", and an earlier run's answer would then be taken for the current one's.
 */
@ApplicationScoped
public class EarlierRunAnswers {

    @Inject ReviewRoundLock rounds;
    @Inject ReviewLifecycleService lifecycle;
    @Inject TimelineBroadcaster timeline;

    /** Runs {@code step} under the round lock, unless {@code answer} is an earlier run's. */
    void unlessEarlier(ReviewGenerated answer, Runnable step) {
        underLock(new Answer(answer.reviewId(), answer.run(), "ReviewGenerated"), step);
    }

    /** The same for a verify call's answer. */
    void unlessEarlier(FindingsVerified answer, Runnable step) {
        underLock(new Answer(answer.reviewId(), answer.run(), "FindingsVerified"), step);
    }

    /** Whether {@code run} is one before the review's current run. Null, a run nobody named, is not. */
    boolean isEarlier(String reviewId, Integer run) {
        return run != null && run < lifecycle.currentState(reviewId).round();
    }

    /** Runs {@code step} under the round lock: a re-run on the same head starts before it or after it, never within. */
    void whileNoReRunStarts(String reviewId, Runnable step) {
        rounds.holding(reviewId, () -> {
            step.run();
            return true;
        });
    }

    private void underLock(Answer answer, Runnable step) {
        rounds.holding(answer.reviewId(), () -> {
            if (isEarlier(answer.reviewId(), answer.run())) {
                timeline.record("result", "dropped:" + answer.event(), answer.reviewId(), "an earlier run's answer");
                return false;
            }
            step.run();
            return true;
        });
    }

    private record Answer(String reviewId, Integer run, String event) {
    }
}
