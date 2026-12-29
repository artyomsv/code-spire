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
     * @param planSteps how many steps of the plan a build holds; null for a repair, and for a plan that was built as one step
     * @param landFix why this head needed a land fix later, which says how the push ended; null when it needed none
     */
    record Push(String head, String runId, Kind kind, UUID request, Instant at, String landFix, Integer planSteps) {
        private Push needed(String reason) {
            return new Push(head, runId, kind, request, at, reason, planSteps);
        }
    }

    private final List<Push> pushes = new ArrayList<>();
    /** The repair that the next push belongs to; null for the build. */
    private WorkItemEvent request;
    /** What went to delivery since that request; null before. */
    private WorkExecution delivering;

    private WorkPushes() {
    }

    /** The oldest first. */
    static List<Push> of(List<EventEnvelope> events) {
        long generation = ((WorkItemEvent) events.getLast().payload()).generation();
        WorkPushes found = new WorkPushes();
        for (EventEnvelope event : events) {
            WorkItemEvent fact = (WorkItemEvent) event.payload();
            if (fact.generation() == generation && fact.progress().execution() != null) found.read(fact, event.occurredAt());
        }
        return List.copyOf(found.pushes);
    }

    private void read(WorkItemEvent fact, Instant at) {
        WorkExecution execution = fact.progress().execution();
        if (LAND_FIX_REQUESTED.equals(fact.milestone()))
            pushes.replaceAll(push -> push.head().equals(execution.head()) ? push.needed(fact.reason()) : push);
        if (LAND_FIX_REQUESTED.equals(fact.milestone()) || WorkReviewFixLifecycle.REVIEW_FIX_REQUESTED.equals(fact.milestone())) {
            request = fact;
            delivering = null;
        }
        if ("deliver".equals(fact.phase())) delivering = execution;
        if (execution.pullRequest() != null && arrived(fact) && pushes.stream().noneMatch(push -> push.head().equals(execution.head())))
            pushes.add(push(fact, at));
    }

    private boolean arrived(WorkItemEvent fact) {
        if ("deliver".equals(fact.phase()) && "PHASE_COMPLETED".equals(fact.milestone()) || OBSERVED.contains(fact.milestone())) return true;
        // A hand-off keeps the repair's own execution only when its push was confirmed. What it keeps else, the reviewed head
        // or a person's commit, never went to delivery in this repair.
        return WorkReviewFixLifecycle.REVIEW_FIX_HANDED.equals(fact.milestone()) && delivering != null
                && delivering.head().equals(fact.progress().execution().head());
    }

    private Push push(WorkItemEvent fact, Instant at) {
        WorkExecution execution = fact.progress().execution();
        Integer planSteps = fact.steps() == null ? null : fact.steps().completed().size();
        if (request == null) return new Push(execution.head(), execution.runId(), Kind.BUILD, null, at, null, planSteps);
        if (LAND_FIX_REQUESTED.equals(request.milestone())) return new Push(execution.head(), execution.runId(), Kind.LAND_FIX, null, at, null, null);
        return new Push(execution.head(), execution.runId(), Kind.REVIEW_FIX, request.progress().attemptId(), at, null, null);
    }
}
