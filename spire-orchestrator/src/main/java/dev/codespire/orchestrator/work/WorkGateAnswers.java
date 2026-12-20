package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.work.WorkItemTransitions.Decision;
import dev.codespire.orchestrator.work.WorkItemTransitions.Outcome;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Applies one answer under the registry and item locks held by WorkItemTransitions. */
@ApplicationScoped
public class WorkGateAnswers {
    @Inject WorkItemTransitions transitions;
    @Inject WorkItemStore store;
    @Inject WorkClock clock;
    @Inject WorkDraftRegistration registration;
    @Inject WorkStepAssembly stepAssembly;
    @Inject WorkVerifyAcceptances acceptances;

    record Locked(List<EventEnvelope> history, ResolveGate command, WorkItemTransitions.Observation observed) {
        WorkItemEvent current() {
            return (WorkItemEvent) history.getLast().payload();
        }

        String cause() {
            return "gate:" + command.gateId() + ":" + command.key();
        }
    }

    Outcome apply(Connection c, Locked answer) throws SQLException, IOException {
        WorkGate gate = WorkItemTransitions.gateFromHistory(answer.history(), answer.command().gateId());
        Outcome refused = checkCommand(answer, gate);
        if (refused != null) return refused;
        WorkItemEvent current = answer.current();
        Instant now = clock.now();
        if (!now.isBefore(gate.expiresAt()))
            return persistRefusal(c, answer, transitions.expire(current, gate));
        WorkItemTransitions.Observation observed = answer.observed();
        if (observed.evidence().failure() != null) return new Outcome(503, observed.evidence().failure(), current);
        if ("artifacts_unavailable".equals(observed.artifacts().failure()))
            return new Outcome(503, "artifacts_unavailable", current);
        WorkPolicy.Selection selection = transitions.select(observed, current);
        String conflict = new WorkGateEvidence(answer.history(), observed, selection).conflict();
        if (conflict != null) return supersede(c, answer, conflict);
        WorkItemEvent checked = current.decision(observed.policy().revision(), WorkItemTransitions.authority(observed.source()),
                selection, current.phase(), current.workflowStatus(), current.reason(), current.milestone(), gate, current.progress());
        if (answer.command().acceptUnverified())
            return acceptances.apply(c, answer.history(), new WorkVerifyAcceptances.Answered(checked, answer.command(), now));
        return resolve(c, answer, new Checked(checked, now));
    }

    private static Outcome checkCommand(Locked answer, WorkGate gate) {
        ResolveGate command = answer.command();
        WorkItemEvent current = answer.current();
        if (command.key().equals(gate.answerKey()) && command.resolver().equals(gate.resolver())
                && command.channelName().equals(gate.channel()) && Objects.equals(command.note(), gate.note())
                && (command.approve() ? "APPROVED" : "REJECTED").equals(gate.state()))
            return new Outcome(200, "answer_already_applied", current);
        if (Set.of("suspended", "retired").contains(current.workflowStatus()))
            return new Outcome(409, "item_not_active", current);
        if (command.channel() == ResolveGate.Channel.TRACKER && !answer.observed().source().allowedActors().contains(command.resolver()))
            return new Outcome(403, "tracker_actor_not_allowed", current);
        if (command.generation() != gate.generation() || !Objects.equals(command.artifact(), gate.artifact()))
            return new Outcome(409, "gate_binding_mismatch", current);
        if (command.channel() == ResolveGate.Channel.PR_REVIEW && !"land".equals(gate.phase()))
            return new Outcome(409, "pr_review_requires_land_gate", current);
        if (gate.version() != command.expectedVersion() || !"OPEN".equals(gate.state()) || !gate.equals(current.gate()))
            return new Outcome(409, "gate_changed", current);
        return null;
    }

    private Outcome supersede(Connection c, Locked answer, String reason) throws SQLException, IOException {
        WorkItemEvent current = answer.current();
        ResolveGate command = answer.command();
        WorkGate gate = current.gate().resolve("SUPERSEDED", command.resolver(), command.channelName(), command.key(), command.note());
        boolean artifacts = WorkGateEvidence.ARTIFACTS.equals(reason);
        WorkItemEvent next = WorkItemLifecycle.state(current, artifacts ? "awaiting_input" : "stopped", reason,
                "GATE_SUPERSEDED", gate, current.progress().reserve(false));
        if (!artifacts) return persistRefusal(c, answer, next);
        store.appendDecision(c, answer.history(), next, answer.cause());
        return new Outcome(409, reason, answer.observed().artifacts().detail(), next);
    }

    private Outcome persistRefusal(Connection c, Locked answer, WorkItemEvent next) throws SQLException, IOException {
        WorkItemEvent applied = transitions.decide(c, new Decision(answer.history(), next, answer.cause()));
        return new Outcome(409, next.reason(), applied);
    }

    private record Checked(WorkItemEvent waiting, Instant now) {}

    private Outcome resolve(Connection c, Locked answer, Checked checked) throws SQLException, IOException {
        WorkItemEvent item = checked.waiting();
        ResolveGate command = answer.command();
        boolean verifyResult = "verify".equals(item.phase()) && WorkItemLifecycle.VERIFY_RESULT_REASONS.contains(item.reason());
        // Retry build needs the step's start and also grants permission to build again.
        String lost = verifyResult && command.approve() ? stepAssembly.retryRefusal(c, answer.history()) : null;
        if (lost != null) return new Outcome(409, lost, item);
        WorkGate gate = item.gate().resolve(command.approve() ? "APPROVED" : "REJECTED", command.resolver(),
                command.channelName(), command.key(), command.note());
        WorkItemEvent next = item.decision(item.policyRevision(), item.authority(), item.policy(),
                verifyResult && command.approve() ? "build" : item.phase(), item.workflowStatus(), item.reason(),
                "GATE_RESOLVED", gate, item.progress().reserve(false));
        List<EventEnvelope> history = answer.history();
        if (command.approve()) {
            store.appendDecision(c, history, next, "gate-answer:" + command.gateId() + ":" + command.key());
            next = approved(c, checked, new Decision(history, next, "draft-approved:" + command.gateId() + ":" + command.key()));
            history = store.history(item.workItemId());
        } else {
            next = WorkItemLifecycle.state(next, "stopped", verifyResult ? "verify_stopped_by_operator" : "gate_rejected",
                    "GATE_RESOLVED", gate, next.progress());
        }
        WorkItemEvent applied = transitions.decide(c, new Decision(history, next, answer.cause()));
        return new Outcome(200, applied.reason(), applied);
    }

    private WorkItemEvent approved(Connection c, Checked checked, Decision decision)
            throws SQLException, IOException {
        WorkItemEvent item = checked.waiting();
        List<EventEnvelope> history = store.history(item.workItemId());
        if (WorkDraftLifecycle.resultGate(item, item.gate())) {
            WorkItemEvent approved = WorkDraftLifecycle.approved(decision.next());
            store.appendDecision(c, history, approved, decision.cause());
            return registration.afterApproval(c, store.history(item.workItemId()), approved);
        }
        return transitions.enterPrepared(c, history, decision.next(), true, checked.now(),
                WorkItemTransitions.entryMode(decision.history()));
    }
}
