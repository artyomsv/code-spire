package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.ResolveGate;
import dev.codespire.contract.work.WorkAcceptance;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkStepLifecycle;
import dev.codespire.contract.work.WorkVerifyAcceptance;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Accept unverified (ADR-046, amended 2026-12-20): an administrator lets a build whose checks did not run go on. It is
 * a gate answer, so {@link WorkItemTransitions#answer(ResolveGate)} makes every check of an answer first (the version,
 * the binding, the expiry, the policy, the labels) and calls {@link #apply} under the item lock.
 */
@ApplicationScoped
public class WorkVerifyAcceptances {
    @Inject WorkItemTransitions transitions;
    @Inject WorkItemStore store;

    /** An accepting answer of a dashboard operator; the note is required and says why. */
    public record AcceptUnverified(UUID gateId, long expectedVersion, String key, String note, String resolver) {}

    public WorkItemTransitions.Outcome acceptUnverified(AcceptUnverified acceptance) {
        WorkGate gate = transitions.gateFromHistory(transitions.gateItem(acceptance.gateId()), acceptance.gateId());
        return transitions.answer(new ResolveGate(acceptance.gateId(), acceptance.expectedVersion(), acceptance.key(), true, acceptance.note(),
                acceptance.resolver(), ResolveGate.Channel.DASHBOARD, gate.generation(), gate.artifact(), true));
    }

    /**
     * An answer that passed the checks of every gate answer.
     *
     * @param waiting the item at its open gate, under the policy just observed
     */
    record Answered(WorkItemEvent waiting, ResolveGate command, Instant now) {}

    /**
     * Records the acceptance, then moves the item as a passed verify does: a plan step completes and the next one
     * builds, or the last one delivers; an item without steps delivers. No build runs. A delivery gate, when the
     * policy has one, still asks.
     */
    WorkItemTransitions.Outcome apply(Connection c, List<EventEnvelope> history, Answered answered) throws SQLException, IOException {
        WorkItemEvent waiting = answered.waiting();
        String refusal = WorkVerifyAcceptance.refusal(waiting);
        if (refusal != null) return new WorkItemTransitions.Outcome(409, refusal, waiting);
        ResolveGate command = answered.command();
        String id = waiting.workItemId();
        String cause = command.gateId() + ":" + command.key();
        WorkItemLifecycle.EntryMode mode = WorkItemTransitions.entryMode(history);
        WorkItemEvent accepted = accepted(waiting, answered, mode);
        store.appendDecision(c, history, accepted, "gate-answer:" + cause);
        List<EventEnvelope> current = store.history(id);
        WorkItemEvent next = WorkStepLifecycle.asks(waiting, mode) ? WorkStepLifecycle.next(accepted) : null;
        if (next != null) {
            store.appendDecision(c, current, next, "step-accepted:" + cause);
            current = store.history(id);
            mode = WorkItemTransitions.entryMode(current);
        } else {
            next = accepted.decision(accepted.policyRevision(), accepted.authority(), accepted.policy(), WorkItemTransitions.nextPhase(accepted.phase()),
                    accepted.workflowStatus(), accepted.reason(), accepted.milestone(), accepted.gate(), accepted.progress());
        }
        next = transitions.enterPrepared(c, current, next, false, answered.now(), mode);
        WorkItemEvent applied = transitions.decide(c, new WorkItemTransitions.Decision(store.history(id), next, "gate:" + cause));
        return new WorkItemTransitions.Outcome(200, applied.reason(), applied);
    }

    /** The accepted item; one without plan steps completes its one step here, as a passed verify does. */
    private static WorkItemEvent accepted(WorkItemEvent waiting, Answered answered, WorkItemLifecycle.EntryMode mode) {
        ResolveGate command = answered.command();
        WorkGate resolved = waiting.gate().resolve("APPROVED", command.resolver(), command.channelName(), command.key(), command.note());
        WorkItemEvent accepted = WorkVerifyAcceptance.accept(waiting, resolved,
                new WorkAcceptance(command.gateId(), command.resolver(), command.note(), answered.now()));
        return WorkItemLifecycle.state(accepted, accepted.workflowStatus(), accepted.reason(), accepted.milestone(), accepted.gate(),
                WorkStepLifecycle.composedStepCompleted(waiting, accepted.progress(), mode));
    }
}
