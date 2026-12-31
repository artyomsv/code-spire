package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** V200 did not store the pull request. Exclude a try only if its own attempt proves it belonged elsewhere. */
final class WorkCheckRerunHistory {
    private WorkCheckRerunHistory() {}

    record PullRequest(UUID repository, long number) {
        static PullRequest of(WorkItemEvent item) {
            return new PullRequest(item.repositoryId(), item.progress().execution().pullRequest().number());
        }
    }

    static boolean counts(List<EventEnvelope> history, UUID attempt, WorkItemEvent current) {
        Set<PullRequest> found = new HashSet<>();
        for (EventEnvelope event : history) {
            WorkItemEvent item = (WorkItemEvent) event.payload();
            if (item.progress() == null || !attempt.equals(item.progress().attemptId())) continue;
            WorkExecution execution = item.progress().execution();
            if (execution == null || !current.progress().execution().head().equals(execution.head())) continue;
            if (execution.pullRequest() != null && item.repositoryId() != null) found.add(PullRequest.of(item));
        }
        return found.size() != 1 || found.contains(PullRequest.of(current));
    }
}
