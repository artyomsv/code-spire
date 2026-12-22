package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.orchestrator.llm.ReviewRuns;
import dev.codespire.orchestrator.view.TimelineBroadcaster;

/**
 * A review answer of an earlier run on the same head. A Re-run keeps the commit, so the stale-run guard, which compares
 * commits, lets it through: it would be filed and posted as the new run's answer, and the new run's own answer would
 * follow it. It is charged before this is asked, and it changes nothing else. An answer that names no run (an older
 * worker) and a run number that cannot be read keep the behaviour before the run was on the wire: a review that is
 * never posted is worse than one posted twice.
 */
final class EarlierRunAnswers {

    private final ReviewRuns runs;
    private final TimelineBroadcaster timeline;

    EarlierRunAnswers(ReviewRuns runs, TimelineBroadcaster timeline) {
        this.runs = runs;
        this.timeline = timeline;
    }

    /** Runs {@code step} unless {@code answer} is an earlier run's, which is said on the timeline. */
    void unlessEarlier(ReviewGenerated answer, Runnable step) {
        if (isEarlier(answer)) {
            timeline.record("result", "dropped:ReviewGenerated", answer.reviewId(), "an earlier run's answer");
            return;
        }
        step.run();
    }

    private boolean isEarlier(ReviewGenerated answer) {
        if (answer.run() == null) {
            return false;
        }
        int current = runs.roundOrUnknown(answer.reviewId());
        return current != ReviewRuns.UNKNOWN_RUN && answer.run() < current;
    }
}
