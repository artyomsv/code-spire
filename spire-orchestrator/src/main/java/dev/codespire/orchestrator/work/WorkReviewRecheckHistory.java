package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Where an item with checks left stands in its history: its hand-off, and the explicit review starts since. */
final class WorkReviewRecheckHistory {
    /** What may stand after a hand-off while the item still waits in it: a policy save, and a raise of its limits. */
    private static final Set<String> KEEPS_HAND_OFF = Set.of("POLICY_OBSERVED", "POLICY_CLAMPED", "LIMITS_RAISED");

    /** The hand-offs of failed checks that started no batch. */
    private static final Set<String> WITHOUT_BATCH = Set.of("review_fix_checks_insufficient", "review_fix_checks_unlocated", "review_fix_checks_external",
            "review_fix_checks_rerun_refused", "review_fix_checks_not_restarted");

    private WorkReviewRecheckHistory() {}

    static boolean left(WorkItemEvent item) {
        return "review_fix_checks_left".equals(item.reason()) && waitsInHandOff(item);
    }

    private static boolean waitsInHandOff(WorkItemEvent item) {
        return WorkReviewFixLifecycle.handedOver(item) && (WorkReviewFixLifecycle.REVIEW_FIX_HANDED.equals(item.milestone())
                || KEEPS_HAND_OFF.contains(item.milestone()));
    }

    static boolean candidate(WorkItemEvent item) {
        return left(item) || waitsInHandOff(item)
                && WITHOUT_BATCH.contains(item.reason());
    }

    static boolean retry(WorkItemEvent item, WorkItemStore store) {
        return candidate(item) && retry(store.history(item.workItemId()));
    }

    /** Whether a Recheck of the item may repair the checks that were left. */
    static boolean retry(List<EventEnvelope> history) {
        WorkItemEvent item = last(history);
        return left(item) || candidate(item) && start(history) >= 0;
    }

    /** The history up to the hand-off the item still waits in, without the later events that only observed or raised its policy. */
    static List<EventEnvelope> handed(List<EventEnvelope> history) {
        return history.subList(0, handoffFacts(WorkItemTransitions.facts(history)).size());
    }

    static List<WorkItemEvent> handoffFacts(List<WorkItemEvent> facts) {
        int size = facts.size();
        while (size > 1 && keepsPlace(facts.get(size - 2), facts.get(size - 1))) size--;
        return facts.subList(0, size);
    }

    private static boolean keepsPlace(WorkItemEvent before, WorkItemEvent event) {
        return KEEPS_HAND_OFF.contains(event.milestone()) && before.generation() == event.generation()
                && before.phase().equals(event.phase()) && before.workflowStatus().equals(event.workflowStatus())
                && Objects.equals(before.reason(), event.reason())
                && Objects.equals(before.progress().attemptId(), event.progress().attemptId())
                && Objects.equals(before.progress().execution(), event.progress().execution())
                && Objects.equals(before.preparation(), event.preparation());
    }

    static WorkItemEvent last(List<EventEnvelope> history) {
        return (WorkItemEvent) history.getLast().payload();
    }

    /** Follow only explicit attempts ending without a batch. Re-prove the original build on each command. */
    static List<WorkItemEvent> original(List<EventEnvelope> history) {
        WorkItemEvent current = last(history);
        history = handed(history);
        WorkItemEvent prior = last(history);
        if (!prior.authority().sameDecisionAuthority(current.authority())) return List.of();
        while (!left(prior)) {
            int index = start(history);
            if (index < 1 || !candidate(prior)) return List.of();
            index = revisionBefore(history, index);
            if (index == 0) return List.of();
            history = handed(history.subList(0, index));
            prior = last(history);
            if (prior.generation() != current.generation() || !prior.authority().sameDecisionAuthority(current.authority())
                    || !current.progress().execution().equals(prior.progress().execution())
                    || !current.preparation().equals(prior.preparation())) return List.of();
        }
        return WorkItemTransitions.facts(history);
    }

    /** Index of the explicit review start. A later attempt never inherits its authorization. */
    static int start(List<EventEnvelope> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            EventEnvelope event = history.get(i);
            if ("PHASE_STARTED".equals(((WorkItemEvent) event.payload()).milestone()))
                return event.correlationId() != null && event.correlationId().startsWith("checks-recheck:") ? i : -1;
        }
        return -1;
    }

    /** The revision the review start at {@code start} was decided on: without the POLICY_CLAMPED written with it. */
    static int revisionBefore(List<EventEnvelope> history, int start) {
        int revision = start;
        while (revision > 0 && "POLICY_CLAMPED".equals(((WorkItemEvent) history.get(revision - 1).payload()).milestone())) revision--;
        return revision;
    }
}
