package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * What the factory pushed to the pull request in an item's current attempt, for the Deliver step. Only a fact that says a
 * push arrived makes a row: a repair keeps its pull request while it builds and verifies, so an execution with a pull request
 * alone is no push. A person's push is in no fact of the item.
 */
final class WorkPushes {
    private static final String LAND_FIX_REQUESTED = "LAND_FIX_REQUESTED";
    /** A delivery that was only observed, after a stop or a takeover. */
    private static final Set<String> OBSERVED = Set.of("PUBLICATION_LINKED", "PUBLICATION_OBSERVED");

    enum Kind { BUILD, REVIEW_FIX, LAND_FIX }

    /**
     * @param request the review fix that asked for it, the id of its round; null for the other kinds
     * @param at when the factory recorded the push
     */
    record Push(String head, String runId, Kind kind, UUID request, Instant at) {
    }

    private WorkPushes() {
    }

    /** The oldest first. */
    static List<Push> of(List<EventEnvelope> events) {
        long generation = ((WorkItemEvent) events.getLast().payload()).generation();
        List<Push> pushes = new ArrayList<>();
        WorkItemEvent request = null;
        for (EventEnvelope event : events) {
            WorkItemEvent fact = (WorkItemEvent) event.payload();
            if (fact.generation() != generation) continue;
            if (isRequest(fact)) request = fact;
            WorkExecution execution = fact.progress().execution();
            if (execution == null || execution.pullRequest() == null || !arrived(fact, request)) continue;
            if (pushes.stream().noneMatch(push -> push.head().equals(execution.head())))
                pushes.add(push(execution, request, event.occurredAt()));
        }
        return List.copyOf(pushes);
    }

    private static boolean isRequest(WorkItemEvent fact) {
        return WorkReviewFixLifecycle.REVIEW_FIX_REQUESTED.equals(fact.milestone()) || LAND_FIX_REQUESTED.equals(fact.milestone());
    }

    private static boolean arrived(WorkItemEvent fact, WorkItemEvent request) {
        if ("deliver".equals(fact.phase()) && "PHASE_COMPLETED".equals(fact.milestone()) || OBSERVED.contains(fact.milestone())) return true;
        // A hand-off keeps the fix's own execution only when its push was confirmed, else the reviewed one.
        return WorkReviewFixLifecycle.REVIEW_FIX_HANDED.equals(fact.milestone()) && request != null
                && request.progress().execution() != null
                && !fact.progress().execution().runId().equals(request.progress().execution().runId());
    }

    private static Push push(WorkExecution execution, WorkItemEvent request, Instant at) {
        if (request == null) return new Push(execution.head(), execution.runId(), Kind.BUILD, null, at);
        if (LAND_FIX_REQUESTED.equals(request.milestone())) return new Push(execution.head(), execution.runId(), Kind.LAND_FIX, null, at);
        return new Push(execution.head(), execution.runId(), Kind.REVIEW_FIX, request.progress().attemptId(), at);
    }
}
