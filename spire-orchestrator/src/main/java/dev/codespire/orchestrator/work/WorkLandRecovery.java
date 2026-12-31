package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.work.WorkItemControl.LandRequest;
import dev.codespire.orchestrator.work.WorkItemTransitions.Outcome;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotFoundException;
import java.util.List;
import java.util.UUID;

/** An explicit request for new consent on the reviewed execution of a historical stop. */
@ApplicationScoped
public class WorkLandRecovery {
    static final String CAUSE = "recover-land:";
    @Inject WorkItemTransitions transitions;
    @Inject WorkItemStore store;
    @Inject WorkLandReads reads;
    @Inject WorkLandGateAnswers answers;
    @Inject WorkClock clock;

    Outcome recover(LandRequest request) {
        List<EventEnvelope> snapshot = store.history(request.id());
        if (snapshot.isEmpty()) throw new NotFoundException();
        WorkItemEvent reference = (WorkItemEvent) snapshot.getLast().payload();
        if (snapshot.size() != request.expected()) return new Outcome(409, "work_item_changed", reference);
        if (WorkLandRecoveryHistory.waiting(snapshot).isEmpty()) return unavailable(reference);

        var observed = transitions.observe(reference);
        if (observed.evidence().failure() != null) return new Outcome(503, observed.evidence().failure(), reference);
        if ("artifacts_unavailable".equals(observed.artifacts().failure())) return new Outcome(503, "artifacts_unavailable", reference);
        var requirements = new WorkLandReads.AnswerRequirements(WorkContinuedLand.continued(snapshot), true);
        String failure = reads.answerFailure(reference, observed.source(), requirements);
        return transitions.underLock(request.id(), (c, history, item) -> {
            if (history.size() != request.expected()) return new Outcome(409, "work_item_changed", item);
            var waiting = WorkLandRecoveryHistory.waiting(history);
            if (waiting.isEmpty()) return unavailable(item);
            if (!transitions.current(c, observed)) return new Outcome(503, "authority_changed_during_read", item);
            var selection = transitions.select(observed, item);
            // The old change may have been undone. All non-freshness conflicts still veto recovery.
            String conflict = new WorkGateEvidence(waiting, observed, selection).conflict(WorkGateEvidence.Decision.CONTINUE);
            if (conflict != null && !WorkGateEvidence.freshness(conflict)) return new Outcome(409, conflict, item);
            Outcome refused = answers.refusal(c, item, observed, requirements, failure);
            if (refused != null) return refused;

            var audit = WorkLandTransitions.recorded(item).action(request.subject(), request.note(), item.gate().artifact());
            var checked = item.decision(observed.policy().revision(), WorkItemTransitions.authority(observed.source()),
                    selection, item.phase(), item.workflowStatus(), item.reason(), item.milestone(), item.gate(), item.progress());
            var next = WorkLandGateAnswers.replacement(checked.controlled(audit), history, clock.now());
            store.appendDecision(c, history, next, CAUSE + UUID.randomUUID());
            return new Outcome(200, next.reason(), next);
        });
    }

    private static Outcome unavailable(WorkItemEvent item) {
        return new Outcome(409, "land_recovery_unavailable", item);
    }
}
