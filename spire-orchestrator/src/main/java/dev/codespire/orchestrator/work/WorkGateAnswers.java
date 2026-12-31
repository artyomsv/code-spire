package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.factory.FixPermissionService;
import dev.codespire.orchestrator.work.WorkItemTransitions.Decision;
import dev.codespire.orchestrator.work.WorkItemTransitions.Measured;
import dev.codespire.orchestrator.work.WorkItemTransitions.Outcome;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;

/** Reads remote evidence before locking the registry and item to apply one gate answer. */
@ApplicationScoped
public class WorkGateAnswers {
    @Inject DataSource dataSource;
    @Inject BuildDefaults defaults;
    @Inject FixPermissionService permissions;
    @Inject WorkRetryStores retryStores;
    @Inject WorkItemTransitions transitions;
    @Inject WorkItemStore store;
    @Inject WorkClock clock;
    @Inject WorkLandGateAnswers landAnswers;
    @Inject WorkDraftRegistration registration;
    @Inject WorkStepAssembly stepAssembly;
    @Inject WorkVerifyAcceptances acceptances;
    @Inject WorkVerifyHistory verifyHistory;
    @Inject WorkPreparationSweep branches;

    /** Expiry can only act on the current gate in the locked history. */
    void expire(Connection c, List<EventEnvelope> history, UUID gateId) throws SQLException, IOException {
        var item = (WorkItemEvent) history.getLast().payload();
        WorkGate gate = item.gate();
        if (gate == null || !gate.id().equals(gateId) || !"OPEN".equals(gate.state())
                || gate.expiresAt() == null || clock.now().isBefore(gate.expiresAt())) return;
        transitions.decide(c, new Decision(history, expired(item, gate), "gate-expiry:" + gateId));
    }

    private static WorkItemEvent expired(WorkItemEvent item, WorkGate gate) {
        return WorkItemTransitions.state(item, "stopped", "gate_expired", "WORK_ITEM_REFUSED",
                gate.resolve("EXPIRED", null, null, null), item.progress().reserve(false));
    }

    Outcome answer(ResolveGate command, Measured measured, WorkActivityPoller.Interval interval) {
        return resolve(command, measured, interval, Intent.ANSWER);
    }

    private enum Intent { ANSWER, REFRESH_LAND }

    Outcome refreshLand(UUID id, long version, String key, String note, String subject) {
        WorkGate gate = transitions.gateFromHistory(transitions.gateItem(id), id);
        ResolveGate command = new ResolveGate(id, version, key, true, note, subject, ResolveGate.Channel.DASHBOARD,
                gate.generation(), gate.artifact());
        return resolve(command, null, null, Intent.REFRESH_LAND);
    }

    private Outcome resolve(ResolveGate command, Measured measured, WorkActivityPoller.Interval interval, Intent intent) {
        String id = transitions.gateItem(command.gateId());
        // Here and not under the lock, because this can ask a build store over the network. The gate stays open.
        if (retryStores.refuses(id, command)) return new Outcome(503, WorkRetryStores.SILENT, transitions.require(id));
        List<EventEnvelope> snapshot = store.history(id);
        WorkItemEvent reference = (WorkItemEvent) snapshot.getLast().payload();
        WorkItemTransitions.Observation observed = transitions.observe(reference);
        Evidence evidence = evidence(command, snapshot, observed);
        if (measured != null && !WorkItemTransitions.authority(measured.source()).equals(WorkItemTransitions.authority(observed.source())))
            return new Outcome(503, "authority_changed_during_read", transitions.require(id));
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                if (!transitions.current(c, observed)) return new Outcome(503, "authority_changed_during_read", transitions.require(id));
                // An override saved after the channel's read (a DENY) holds the repository row until it commits.
                if (measured != null && permissions.overrideRevision(c, observed.source().repositoryId(), command.resolver())
                        != measured.overrideRevision()) return new Outcome(503, "authority_changed_during_read", transitions.require(id));
                boolean setupChanged = evidence.restart() && defaults.get(c, reference.repositoryId(), true).revision()
                        != reference.draft().setupRevision();
                WorkItemTransitions.lockItem(c, id);
                if (evidence.restart() && (setupChanged || evidence.baseFailure() != null))
                    return new Outcome(409, setupChanged ? "build_defaults_changed" : evidence.baseFailure(), transitions.require(id));
                if (interval != null && !interval.current(c, id)) return new Outcome(409, "activity_interval_ended", transitions.require(id));
                return apply(c, new Locked(store.history(id), command, observed, evidence.land(), measured), intent);
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
            catch (IOException failure) { throw new IllegalStateException("Cannot encode gate decision", failure); }
        });
    }

    private record Evidence(boolean restart, String baseFailure, WorkLandGateAnswers.Evidence land) {}

    /** Read remote evidence before taking the registry and item locks. */
    private Evidence evidence(ResolveGate command, List<EventEnvelope> snapshot, WorkItemTransitions.Observation observed) {
        WorkItemEvent reference = (WorkItemEvent) snapshot.getLast().payload();
        boolean restart = command.approve() && "plan".equals(reference.phase()) && reference.gate() != null
                && command.gateId().equals(reference.gate().id()) && "OPEN".equals(reference.gate().state())
                && reference.preparation() != null && reference.draft() != null && !reference.draft().planApproved();
        String baseFailure = restart ? restartBaseFailure(reference) : null;
        WorkLandGateAnswers.Evidence land = command.approve() && "land".equals(reference.phase()) && reference.gate() != null
                && command.gateId().equals(reference.gate().id()) && "OPEN".equals(reference.gate().state())
                ? landAnswers.observe(snapshot, observed, command) : null;
        return new Evidence(restart, baseFailure, land);
    }

    private String restartBaseFailure(WorkItemEvent item) {
        try {
            String head = branches.head(item, item.preparation().baseBranch());
            return item.preparation().baseCommit().equals(head) ? null : "prepared_base_changed";
        } catch (RuntimeException unavailable) {
            return "prepared_base_unavailable";
        }
    }

    record Locked(List<EventEnvelope> history, ResolveGate command, WorkItemTransitions.Observation observed,
                  WorkLandGateAnswers.Evidence land, Measured measured) {
        WorkItemEvent current() {
            return (WorkItemEvent) history.getLast().payload();
        }

        String cause() {
            return "gate:" + command.gateId() + ":" + command.key();
        }
    }

    private Outcome apply(Connection c, Locked answer, Intent intent) throws SQLException, IOException {
        WorkGate gate = WorkGateHistory.read(answer.history(), answer.command().gateId());
        if (intent == Intent.REFRESH_LAND && (!"land".equals(gate.phase()) || !"OPEN".equals(gate.state())))
            return new Outcome(409, "gate_changed", answer.current());
        Outcome refused = checkCommand(answer, gate);
        if (refused != null) return refused;
        WorkItemEvent current = answer.current();
        Instant now = clock.now();
        if (!now.isBefore(gate.expiresAt()))
            return persistRefusal(c, answer, expired(current, gate));
        WorkItemTransitions.Observation observed = answer.observed();
        if (observed.evidence().failure() != null) return new Outcome(503, observed.evidence().failure(), current);
        if ("artifacts_unavailable".equals(observed.artifacts().failure()))
            return new Outcome(503, "artifacts_unavailable", current);
        WorkPolicy.Selection selection = transitions.select(observed, current);
        WorkGateEvidence evidence = new WorkGateEvidence(answer.history(), observed, selection);
        boolean approve = answer.command().approve();
        String conflict = evidence.conflict(approve ? WorkGateEvidence.Decision.CONTINUE : WorkGateEvidence.Decision.REJECT);
        // A refresh may only replace or hand off a stale decision, even if the preview is now obsolete.
        if (intent == Intent.REFRESH_LAND && !WorkGateEvidence.freshness(conflict))
            return new Outcome(409, "land_refresh_unavailable", current);
        // Reject grants no new authority. Keep the bound snapshot even if it no longer selects a profile.
        if (!approve && conflict == null)
            return reject(c, answer);
        WorkItemEvent checked = current.decision(observed.policy().revision(), WorkItemTransitions.authority(observed.source()),
                selection, current.phase(), current.workflowStatus(), current.reason(), current.milestone(), gate, current.progress());
        Checked decision = new Checked(checked, now, observed.artifacts());
        if (evidence.canReauthorizeVerify(conflict) && verifyHistory.stillHeld(c, checked))
            return reopen(c, answer, new Evaluated(decision, conflict));
        return decide(c, answer, new Evaluated(decision, conflict));
    }

    private record Evaluated(Checked checked, String conflict) {}

    private Outcome decide(Connection c, Locked answer, Evaluated evaluated) throws SQLException, IOException {
        Checked decision = evaluated.checked();
        String conflict = evaluated.conflict();
        WorkItemEvent checked = decision.waiting();
        if (answer.command().approve() && "land".equals(checked.phase()) && (conflict == null || WorkGateEvidence.freshness(conflict))) {
            Outcome refusedLand = landAnswers.refusal(c, answer, conflict);
            if (refusedLand != null) return refusedLand;
            if (conflict != null) return reopen(c, answer, evaluated);
        }
        if (conflict != null) return supersede(c, answer, conflict);
        if (answer.command().acceptUnverified())
            return acceptances.apply(c, answer.history(), new WorkVerifyAcceptances.Answered(checked, answer.command(), decision.now()));
        return approve(c, answer, decision);
    }

    private static Outcome checkCommand(Locked answer, WorkGate gate) {
        ResolveGate command = answer.command();
        WorkItemEvent current = answer.current();
        // A protected-path refusal has its own answers (Retry, Deliver, Stop); this one cannot apply to it.
        if (gate.refusal() != null) return new Outcome(409, "refusal_decision_required", current);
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
        if ("land".equals(gate.phase()) && command.acceptUnverified())
            return new Outcome(409, "gate_binding_mismatch", current);
        if (command.channel() == ResolveGate.Channel.PR_REVIEW && WorkContinuedLand.requiresExplicitAnswer(answer.history()))
            return new Outcome(409, "explicit_land_answer_required", current);
        return null;
    }

    private static WorkGate superseded(Locked answer) {
        ResolveGate command = answer.command();
        return answer.current().gate().resolve("SUPERSEDED", command.resolver(), command.channelName(), command.key(), command.note());
    }

    /** A held verify result or a land decision invalidated by a freshness conflict. */
    private Outcome reopen(Connection c, Locked answer, Evaluated reopen) throws SQLException, IOException {
        Checked checked = reopen.checked();
        String reason = reopen.conflict();
        // Stopping even briefly would queue a hold. Keep the reservation until a hand-off releases it.
        WorkItemEvent previous = WorkItemLifecycle.state(answer.current(), "awaiting_input", reason,
                "GATE_SUPERSEDED", superseded(answer), answer.current().progress());
        store.appendDecision(c, answer.history(), previous, answer.cause());
        List<EventEnvelope> history = store.history(previous.workItemId());
        WorkItemEvent item = checked.waiting();
        WorkItemEvent fresh;
        if (!"land".equals(item.phase())) {
            fresh = WorkItemLifecycle.verifyResultGate(item, previous, history.size(), checked.now(),
                    UUID.randomUUID(), item.progress().execution().verification());
        } else if (WorkContinuedLand.authorized(item.policy(), history)) {
            fresh = WorkGateOpenings.approvalGate(item, previous,
                    new WorkItemLifecycle.GateOpening(history.size(), checked.now(), UUID.randomUUID()));
        } else {
            fresh = WorkItemLifecycle.landHanded(item, WorkLandSweep.LAND_POLICY_CHANGED);
        }
        store.appendDecision(c, history, fresh, "reopen:" + answer.cause());
        return new Outcome(409, reason, fresh);
    }

    private Outcome supersede(Connection c, Locked answer, String reason) throws SQLException, IOException {
        WorkItemEvent current = answer.current();
        boolean artifacts = WorkGateEvidence.ARTIFACTS.equals(reason);
        WorkItemEvent next = WorkItemLifecycle.state(current, artifacts ? "awaiting_input" : "stopped", reason,
                "GATE_SUPERSEDED", superseded(answer), current.progress().reserve(false));
        if (!artifacts) return persistRefusal(c, answer, next);
        store.appendDecision(c, answer.history(), next, answer.cause());
        return new Outcome(409, reason, answer.observed().artifacts().detail(), next);
    }

    private Outcome persistRefusal(Connection c, Locked answer, WorkItemEvent next) throws SQLException, IOException {
        WorkItemEvent applied = transitions.decide(c, new Decision(answer.history(), next, answer.cause()));
        return new Outcome(409, next.reason(), applied);
    }

    /** The item checked against the gate, when, and the tickets read for it (an approved plan is reviewed against them). */
    private record Checked(WorkItemEvent waiting, Instant now, WorkArtifacts.Evidence artifacts) {}

    private static boolean verifyResult(WorkItemEvent item) {
        return "verify".equals(item.phase()) && WorkItemLifecycle.VERIFY_RESULT_REASONS.contains(item.reason());
    }

    private Outcome reject(Connection c, Locked answer) throws SQLException, IOException {
        WorkItemEvent item = answer.current();
        ResolveGate command = answer.command();
        WorkGate gate = item.gate().resolve("REJECTED", command.resolver(), command.channelName(), command.key(), command.note());
        String reason = verifyResult(item) ? "verify_stopped_by_operator" : "gate_rejected";
        WorkItemEvent stopped = WorkItemLifecycle.state(item, "stopped", reason, "GATE_RESOLVED", gate,
                item.progress().reserve(false));
        // Automatic refusal handling would hand an interrupted fix back to the operator.
        WorkItemStops.stopLandFix(c, WorkItemTransitions.facts(answer.history()));
        store.appendDecision(c, answer.history(), stopped, answer.cause());
        return new Outcome(200, reason, stopped);
    }

    private Outcome approve(Connection c, Locked answer, Checked checked) throws SQLException, IOException {
        WorkItemEvent item = checked.waiting();
        ResolveGate command = answer.command();
        boolean verifyResult = verifyResult(item);
        // Retry build starts from the applied result and the step's start, and grants permission to build again.
        if (verifyResult && verifyHistory.resultPending(c, item.progress().execution().verification()))
            return new Outcome(503, "verify_result_pending", item);
        String lost = verifyResult ? stepAssembly.retryRefusal(c, answer.history()) : null;
        if (lost != null) return new Outcome(409, lost, item);
        WorkGate gate = item.gate().resolve("APPROVED", command.resolver(),
                command.channelName(), command.key(), command.note());
        WorkItemEvent next = item.decision(item.policyRevision(), item.authority(), item.policy(),
                verifyResult ? "build" : item.phase(), item.workflowStatus(), item.reason(),
                "GATE_RESOLVED", gate, item.progress().reserve(false));
        List<EventEnvelope> history = answer.history();
        store.appendDecision(c, history, next, "gate-answer:" + command.gateId() + ":" + command.key());
        next = approved(c, checked, new Decision(history, next, "draft-approved:" + command.gateId() + ":" + command.key()));
        history = store.history(item.workItemId());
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
        WorkItemEvent approved = decision.next();
        if ("plan".equals(item.phase()) && item.preparation() != null && item.draft() != null && !item.draft().planApproved())
            approved = approved.drafted(item.draft().approved("plan"));
        return transitions.enterPrepared(c, history, approved, true, checked.now(),
                WorkItemTransitions.entryMode(decision.history()), checked.artifacts());
    }
}
