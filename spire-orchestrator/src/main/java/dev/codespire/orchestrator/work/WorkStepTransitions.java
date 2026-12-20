package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkDraftLifecycle;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkStepLifecycle;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * The transitions of a plan step that the hard-coded phase order does not know (M4 slice 3, §6.6, A2, decision 7), as
 * {@link WorkLandTransitions} holds land's: each decision is {@link WorkStepLifecycle}'s, made under the item lock.
 */
@ApplicationScoped
public class WorkStepTransitions {
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkClock clock;
    @Inject WorkStepAssembly assembly;

    /** What a failed run of the current step bought, and the run it failed for. */
    record Failure(String runId, String cause, WorkItemTransitions.PhaseResult usage, List<RunResult.BlockedChange> blocked) {
        Failure(String runId, String cause, WorkItemTransitions.PhaseResult usage) {
            this(runId, cause, usage, List.of());
        }
    }

    /**
     * A push refusal opens its own gate even on step one. For other failures of a later step the verify gate opens on the chain
     * run's head instead of failing the item. Null when the failure is not such a step's: the ordinary completion
     * decides it then, as it decides every other build.
     */
    WorkItemTransitions.Outcome runFailed(String id, Failure failure) {
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                WorkItemTransitions.lockItem(c, id);
                List<EventEnvelope> history = store.history(id);
                WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
                WorkItemLifecycle.EntryMode mode = WorkItemTransitions.entryMode(history);
                UUID attempt = failure.usage().attemptId();
                if (completed(c, attempt)) return new WorkItemTransitions.Outcome(200, "result_already_applied", item);
                if (!"active".equals(item.workflowStatus()) || !Objects.equals(attempt, item.progress().attemptId())) return null;
                var opening = new WorkItemLifecycle.GateOpening(history.size(), clock.now(), UUID.randomUUID());
                WorkItemEvent next;
                if (!failure.blocked().isEmpty()) {
                    if (!"build".equals(item.phase()) || !WorkStepLifecycle.asks(item, mode)) return null;
                    var refusal = new WorkGate.Refusal(attempt, failure.runId(), item.steps().index() + 1, failure.blocked());
                    next = WorkStepLifecycle.pushRefused(item, refusal, usageOf(failure.usage()), opening);
                } else {
                    if (!WorkStepLifecycle.routesRunFailure(item, mode) || verifyOff(item)) return null;
                    next = WorkStepLifecycle.stepRunFailed(item, runFailure(c, failure), opening);
                }
                next = transitions.decide(c, new WorkItemTransitions.Decision(history, next, "phase-result:" + attempt));
                return new WorkItemTransitions.Outcome(200, next.reason(), next);
            } catch (SQLException failed) {
                throw WorkSourceRegistry.database(failed);
            } catch (java.io.IOException failed) {
                throw new IllegalStateException("Cannot encode a plan step's failure", failed);
            }
        });
    }

    /**
     * Whether a plan step's ready names a start other than the one its dispatch required (A2): a head off the chain. The
     * run worker never replaces a required start, so only a crafted or crossed result differs. A build with no required
     * start may have fallen back to the base, and is not compared.
     */
    boolean offTheChain(RunResult.RunWorkReady ready) {
        try (Connection c = dataSource.getConnection();
             PreparedStatement ps = c.prepareStatement("SELECT required_start_head FROM work_run_effect WHERE run_id=?")) {
            ps.setString(1, ready.runId());
            try (ResultSet rs = ps.executeQuery()) {
                String required = rs.next() ? rs.getString(1) : null;
                if (required == null || required.equals(ready.startFromHead())) return false;
            }
            mismatch(c, ready.runId());
            return true;
        } catch (SQLException failed) {
            throw WorkSourceRegistry.database(failed);
        }
    }

    /**
     * Whether a ready that says it committed nothing is refused (decision 14): one for an item without a plan cursor, for
     * a finished cursor, inside a land fix, at a head other than the step's start, or from a run that started from a
     * checkpoint, which always bundles its start and so holds nothing when it says it is empty (amendment 3). It fails as
     * a failed run does, so a composed item never verifies its unchanged base and an idle land fix is handed over.
     *
     * <p>Judged only while the build attempt the ready names is the current one and still open: none of these facts
     * changes then, and the completion checks the attempt again under the lock. A ready replayed after its completion
     * committed, or one whose attempt was replaced, is left to that completion, which answers it as already applied or
     * late; judged against the state its own completion left, it was refused and lost its step's summary.
     */
    boolean refusedEmpty(RunResult.RunWorkReady ready) {
        if (!ready.empty()) return false;
        List<EventEnvelope> history = store.history(ready.work().workItemId());
        if (history.isEmpty()) return false;
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        UUID attempt = ready.work().buildAttemptId();
        try (Connection c = dataSource.getConnection()) {
            if (!attempt.equals(item.progress().attemptId()) || completed(c, attempt)) return false;
            WorkItemLifecycle.EntryMode mode = WorkItemTransitions.entryMode(history);
            if (ready.startFromHead() == null && WorkStepLifecycle.acceptsEmpty(item, mode, ready.head())) return false;
            mismatch(c, ready.runId());
            return true;
        } catch (SQLException failed) {
            throw WorkSourceRegistry.database(failed);
        }
    }

    private static void mismatch(Connection c, String runId) throws SQLException {
        try (PreparedStatement note = c.prepareStatement("UPDATE work_run_effect SET reason='phase_evidence_mismatch' WHERE run_id=?")) {
            note.setString(1, runId);
            note.executeUpdate();
        }
    }

    private static WorkStepLifecycle.RunFailure runFailure(Connection c, Failure failure) throws SQLException {
        boolean missing = RunFailureCause.of(failure.cause()) == RunFailureCause.CHECKPOINT_MISSING;
        WorkItemTransitions.PhaseResult usage = failure.usage();
        return new WorkStepLifecycle.RunFailure(usage.attemptId(), missing, missing ? requiredStart(c, failure.runId()) : null,
                usageOf(usage));
    }

    private static WorkDraftLifecycle.RunUsage usageOf(WorkItemTransitions.PhaseResult usage) {
        return new WorkDraftLifecycle.RunUsage(usage.wallSeconds(), usage.costMillicents(), usage.calls(), usage.usageKnown());
    }

    public record Resolution(UUID gateId, long expectedVersion, long generation, UUID attemptId,
                             String key, String resolver, String note) {}

    String retryRestriction(Connection c, WorkItemEvent item) throws SQLException {
        if (item.progress().usageUnknown()) return "run_usage_unknown";
        if (!item.progress().within(item.policy().limits(), "build")) return "policy_cap_reached";
        if (item.policy().selected() == null || "off".equals(item.policy().effective().getOrDefault(WorkPolicy.Phase.BUILD, "off")))
            return "build_off";
        var start = assembly.refusalStart(c, item);
        if (start.isEmpty()) return WorkStepAssembly.CHECKPOINT_LOST;
        if (start.orElseThrow().failure().length() > WorkVerifyHistory.MAX_PROMPT_SECTION_CHARS)
            return "retry_exclusions_too_long";
        return null;
    }

    String deliveryRestriction(Connection c, WorkItemEvent item) throws SQLException {
        if (item.steps().lastNonEmpty().isEmpty()) return "no_accepted_changes";
        if (assembly.refusalCheckpoint(c, item).filter(WorkStepAssembly.Start::required).isEmpty())
            return WorkStepAssembly.CHECKPOINT_LOST;
        if (item.progress().usageUnknown()) return "run_usage_unknown";
        if (!item.progress().within(item.policy().limits(), "deliver")) return "policy_cap_reached";
        if (!List.of("pr", "draft_pr").contains(item.policy().effective().getOrDefault(WorkPolicy.Phase.DELIVER, "off")))
            return "deliver_off";
        return null;
    }

    enum Action { RETRY, DELIVER, STOP }

    public WorkItemTransitions.Outcome stop(Resolution answer) {
        return resolve(answer, Action.STOP);
    }

    public WorkItemTransitions.Outcome retry(Resolution answer) {
        return resolve(answer, Action.RETRY);
    }

    /** Both approvals retain the refusal. The resolution event records which phase was authorized. */
    private static boolean applied(List<EventEnvelope> history, WorkGate gate, Action action) {
        if (action == Action.STOP) return "REJECTED".equals(gate.state());
        String phase = action == Action.DELIVER ? "deliver" : "build";
        return "APPROVED".equals(gate.state()) && history.stream().map(event -> (WorkItemEvent) event.payload())
                .anyMatch(event -> "GATE_RESOLVED".equals(event.milestone()) && gate.equals(event.gate())
                        && phase.equals(event.phase()));
    }

    /** Stop needs no remote evidence. Retry and delivery recheck authority like a build approval. */
    WorkItemTransitions.Outcome resolve(Resolution answer, Action action) {
        boolean proceed = action != Action.STOP;
        boolean retry = action == Action.RETRY;
        String id = transitions.gateItem(answer.gateId());
        var observed = proceed ? transitions.observe(store.load(id)) : null;
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                if (proceed && !transitions.current(c, observed))
                    return new WorkItemTransitions.Outcome(503, "authority_changed_during_read", store.load(id));
                WorkItemTransitions.lockItem(c, id);
                List<EventEnvelope> history = store.history(id);
                WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
                WorkGate gate = item.gate();
                if (gate == null || !answer.gateId().equals(gate.id()) || gate.refusal() == null
                        || answer.generation() != item.generation() || !answer.attemptId().equals(gate.refusal().attemptId()))
                    return new WorkItemTransitions.Outcome(409, "gate_binding_mismatch", item);
                if (applied(history, gate, action) && gate.version() == answer.expectedVersion() + 1
                        && answer.key().equals(gate.answerKey()) && answer.resolver().equals(gate.resolver())
                        && Objects.equals(answer.note(), gate.note()))
                    return new WorkItemTransitions.Outcome(200, "answer_already_applied", item);
                if (gate.version() != answer.expectedVersion() || !WorkStepLifecycle.pendingRefusal(item))
                    return new WorkItemTransitions.Outcome(409, "gate_changed", item);
                WorkItemEvent next;
                if (proceed) {
                    String restriction = retry ? retryRestriction(c, item) : deliveryRestriction(c, item);
                    if (restriction != null) return new WorkItemTransitions.Outcome(409, restriction, item);
                    if (observed.evidence().failure() != null)
                        return new WorkItemTransitions.Outcome(503, observed.evidence().failure(), item);
                    if (observed.artifacts().failure() != null)
                        return new WorkItemTransitions.Outcome(409, observed.artifacts().failure(), item);
                    if (gate.itemRevision() != history.size() || !Objects.equals(gate.artifact(), WorkGate.artifactOf(item))
                            || !Objects.equals(observed.preparation(), item.preparation())
                            || gate.policyRevision() != observed.policy().revision()
                            || !gate.authority().equals(WorkItemTransitions.authority(observed.source()))
                            || !transitions.select(observed, item).equals(item.policy()))
                        return new WorkItemTransitions.Outcome(409, "gate_binding_mismatch", item);
                    var approved = retry ? WorkItemLifecycle.state(item, "waiting_approval", item.reason(), "GATE_RESOLVED",
                            gate.resolve("APPROVED", answer.resolver(), answer.key(), answer.note()), item.progress().reserve(false))
                            : WorkStepLifecycle.deliverAccepted(item, answer.resolver(), answer.key(), answer.note());
                    next = transitions.enterPrepared(c, history, approved, retry, clock.now(), WorkItemTransitions.entryMode(history));
                    if (!"active".equals(next.workflowStatus())) return new WorkItemTransitions.Outcome(409, next.reason(), item);
                    store.appendDecision(c, history, approved, "gate-answer:" + gate.id() + ":" + answer.key());
                    history = store.history(id);
                } else {
                    next = WorkStepLifecycle.stopRefused(item, answer.resolver(), answer.key(), answer.note());
                }
                next = transitions.decide(c, new WorkItemTransitions.Decision(history, next, "gate:" + gate.id() + ":" + answer.key()));
                return new WorkItemTransitions.Outcome(200, next.reason(), next);
            } catch (SQLException failed) {
                throw WorkSourceRegistry.database(failed);
            } catch (java.io.IOException failed) {
                throw new IllegalStateException("Cannot encode a refusal decision", failed);
            }
        });
    }

    /** The start the failed run was dispatched to read, which a missing checkpoint records as lost (decision 11). */
    private static String requiredStart(Connection c, String runId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT required_start_run_id FROM work_run_effect WHERE run_id=?")) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getString(1) : null;
            }
        }
    }

    private static boolean completed(Connection c, UUID attempt) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT state FROM work_phase_attempt WHERE id=?")) {
            ps.setObject(1, attempt);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && "completed".equals(rs.getString(1));
            }
        }
    }

    /** A verify switched off while the step ran has no gate to open; the ordinary completion decides the failure. */
    private static boolean verifyOff(WorkItemEvent item) {
        return item.policy().selected() == null || "off".equals(item.policy().effective().getOrDefault(WorkPolicy.Phase.VERIFY, "off"));
    }
}
