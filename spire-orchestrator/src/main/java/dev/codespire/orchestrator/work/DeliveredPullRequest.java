package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;

import java.util.List;

/** The pull request of an item's current attempt (artyomsv/code-spire#624). */
final class DeliveredPullRequest {

    private DeliveredPullRequest() {
    }

    /**
     * The newest one that this generation recorded, or null before the first delivery. The current execution alone does
     * not say it: a new build starts without one, and the pull request on the forge is still there.
     */
    static PullRequestRef of(List<EventEnvelope> events) {
        List<WorkItemEvent> facts = WorkItemTransitions.facts(events);
        long generation = facts.getLast().generation();
        for (WorkItemEvent fact : facts.reversed()) {
            WorkExecution execution = fact.progress() == null ? null : fact.progress().execution();
            if (execution != null && execution.pullRequest() != null && execution.build().generation() == generation) {
                return execution.pullRequest();
            }
        }
        return null;
    }
}
