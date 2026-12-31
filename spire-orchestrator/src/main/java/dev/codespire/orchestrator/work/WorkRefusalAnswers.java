package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkGate;
import dev.codespire.contract.work.WorkGateOpenings;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkPolicy;
import dev.codespire.contract.work.WorkStepLifecycle;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * The answers to a protected-path refusal (artyomsv/code-spire#629): Retry this step, Deliver accepted steps, or Stop.
 * The refusal gate does not expire, so each answer is checked against the item, the policy and the held work under the
 * item lock, and a decision that a save left behind opens again instead of refusing every answer.
 */
@ApplicationScoped
public class WorkRefusalAnswers {
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkClock clock;
    @Inject WorkStepAssembly assembly;

    public record Resolution(UUID gateId, long expectedVersion, long generation, UUID attemptId,
                             String key, String resolver, String note) {}

    String retryRestriction(Connection c, WorkItemEvent item) throws SQLException {
        if (item.progress().usageUnknown()) return "run_usage_unknown";
        if (!item.progress().within(item.policy().limits(), "build")) return "policy_cap_reached";
        // Every step left builds in at least one run, and the plan delivers only at its end: a retry that cannot reach
        // the end would spend the last run and then lose the accepted steps it could have delivered.
        int left = item.steps().total() - item.steps().index();
        if (item.policy().limits().maxRunsPerItem() - item.progress().runs() < left) return "retry_runs_short";
        if (item.policy().limits().maxStepsPerPlan() - item.progress().steps() < left) return "retry_steps_short";
        if (item.policy().selected() == null || "off".equals(item.policy().effective().getOrDefault(WorkPolicy.Phase.BUILD, "off")))
            return "build_off";
        var start = assembly.refusalStart(c, item);
        if (start.isEmpty()) return WorkStepAssembly.CHECKPOINT_LOST;
        if (start.orElseThrow().failure().length() > WorkVerifyHistory.MAX_PROMPT_SECTION_CHARS)
            return "retry_exclusions_too_long";
        return null;
    }

    /**
     * Why the steps left could not be dispatched under the current policy, whose restrictions open every build prompt and
     * may have grown since the plan was budgeted; null when the worst case still fits.
     */
    static String retryPrompt(WorkItemEvent item, WorkArtifacts.Evidence plan) {
        long worst = StepPromptBudget.worstCase(plan.specification(), plan.steps(), item.steps().index(), PromptPaths.forItem(item));
        return worst > StepPromptBudget.DISPATCH_CHARS ? "retry_prompt_too_long" : null;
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

    /** Paths and attempt identity are on the gate. Derive the current choices and budget from the same item revision. */
    public record RefusalDecision(int totalSteps, List<Integer> acceptedSteps, long remainingBuildRuns,
                                   List<String> actions, String retryUnavailableReason, String deliveryUnavailableReason) {}

    RefusalDecision decisionOf(WorkItemEvent item) {
        if (!WorkStepLifecycle.pendingRefusal(item)) return null;
        try (Connection c = dataSource.getConnection()) {
            String reason = retryRestriction(c, item);
            String delivery = deliveryRestriction(c, item);
            List<String> actions = new ArrayList<>();
            if (reason == null) actions.add("retry");
            if (delivery == null) actions.add("deliver");
            actions.add("stop");
            return new RefusalDecision(item.steps().total(), item.steps().completed().stream().map(step -> step.index() + 1).toList(),
                    Math.max(0, item.policy().limits().maxRunsPerItem() - item.progress().runs()),
                    List.copyOf(actions), reason, delivery);
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    enum Action { RETRY, DELIVER, STOP }

    /** A refusal a save left behind closed, and the same refusal opened again for a new answer. */
    static final String REBOUND = "refusal_rebound_requires_new_decision";

    public WorkItemTransitions.Outcome stop(Resolution answer) {
        return resolve(answer, Action.STOP);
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
        String id = transitions.gateItem(answer.gateId());
        var observed = action != Action.STOP ? transitions.observe(store.load(id)) : null;
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                if (observed != null && !transitions.current(c, observed))
                    return new WorkItemTransitions.Outcome(503, "authority_changed_during_read", store.load(id));
                WorkItemTransitions.lockItem(c, id);
                return answerLocked(c, new Answered(store.history(id), answer, action, observed));
            } catch (SQLException failed) {
                throw WorkSourceRegistry.database(failed);
            } catch (java.io.IOException failed) {
                throw new IllegalStateException("Cannot encode a refusal decision", failed);
            }
        });
    }

    /** One answer under the item lock: the locked history, what was asked, and what Retry or Deliver read first. */
    private record Answered(List<EventEnvelope> history, Resolution answer, Action action, WorkItemTransitions.Observation observed) {
        WorkItemEvent item() {
            return (WorkItemEvent) history.getLast().payload();
        }
    }

    private WorkItemTransitions.Outcome answerLocked(Connection c, Answered answered) throws SQLException, java.io.IOException {
        WorkItemTransitions.Outcome bound = bound(answered);
        if (bound != null) return bound;
        WorkItemEvent item = answered.item();
        Resolution answer = answered.answer();
        if (answered.action() == Action.STOP)
            return decided(c, answered, WorkStepLifecycle.stopRefused(item, answer.resolver(), answer.key(), answer.note()));
        var observed = answered.observed();
        if (observed.evidence().failure() != null) return new WorkItemTransitions.Outcome(503, observed.evidence().failure(), item);
        if (observed.artifacts().failure() != null) return new WorkItemTransitions.Outcome(409, observed.artifacts().failure(), item);
        if (!Objects.equals(item.gate().artifact(), WorkGate.artifactOf(item)) || !Objects.equals(observed.preparation(), item.preparation()))
            return new WorkItemTransitions.Outcome(409, "gate_binding_mismatch", item);
        // A decision a save left behind opens again first: what Retry and Deliver may do is judged on the current policy.
        if (isStale(item, answered.history().size(), new WorkGateEvidence.Live(observed.policy(), observed.source(),
                transitions.select(observed, item)))) return rebind(c, answered);
        String restriction = answered.action() == Action.RETRY ? retryRestriction(c, item) : deliveryRestriction(c, item);
        if (restriction == null && answered.action() == Action.RETRY) restriction = retryPrompt(item, observed.artifacts());
        if (restriction != null) return new WorkItemTransitions.Outcome(409, restriction, item);
        return proceed(c, answered);
    }

    /** The answer's own binding, a replay of an applied answer, and a decision that moved on. Null when it is current. */
    private static WorkItemTransitions.Outcome bound(Answered answered) {
        WorkItemEvent item = answered.item();
        Resolution answer = answered.answer();
        WorkGate gate = item.gate();
        if (gate == null || !answer.gateId().equals(gate.id()) || gate.refusal() == null
                || answer.generation() != item.generation() || !answer.attemptId().equals(gate.refusal().attemptId()))
            return new WorkItemTransitions.Outcome(409, "gate_binding_mismatch", item);
        if (applied(answered.history(), gate, answered.action()) && gate.version() == answer.expectedVersion() + 1
                && answer.key().equals(gate.answerKey()) && answer.resolver().equals(gate.resolver())
                && Objects.equals(answer.note(), gate.note()))
            return new WorkItemTransitions.Outcome(200, "answer_already_applied", item);
        if (gate.version() != answer.expectedVersion() || !WorkStepLifecycle.pendingRefusal(item))
            return new WorkItemTransitions.Outcome(409, "gate_changed", item);
        return null;
    }

    /** Whether the policy, the authority, the labels or the item moved since the refusal opened. */
    static boolean isStale(WorkItemEvent item, int revision, WorkGateEvidence.Live live) {
        WorkGate gate = item.gate();
        return gate.itemRevision() != revision
                || live.policy() != null && gate.policyRevision() != live.policy().revision()
                || live.source() != null && !gate.authority().equals(WorkItemTransitions.authority(live.source()))
                || live.selection() != null && !live.selection().equals(item.policy());
    }

    /**
     * A refusal does not expire, so a save after it opened must not strand the held work: the decision opens again on the
     * current policy and authority, with the same refusal and a new identity, and the operator answers that one.
     */
    private WorkItemTransitions.Outcome rebind(Connection c, Answered answered) throws SQLException, java.io.IOException {
        WorkItemEvent item = answered.item();
        Resolution answer = answered.answer();
        var observed = answered.observed();
        WorkItemEvent closed = item.decision(observed.policy().revision(), WorkItemTransitions.authority(observed.source()),
                // As a verify result gate that opens again: the held build stays reserved through both events.
                transitions.select(observed, item), item.phase(), "awaiting_input", REBOUND, WorkGateEvidence.GATE_SUPERSEDED,
                item.gate().resolve("SUPERSEDED", answer.resolver(), answer.key(), answer.note()), item.progress());
        store.appendDecision(c, answered.history(), closed, "gate:" + item.gate().id() + ":" + answer.key());
        List<EventEnvelope> history = store.history(item.workItemId());
        var opening = new WorkItemLifecycle.GateOpening(history.size(), clock.now(), UUID.randomUUID());
        WorkItemEvent fresh = WorkGateOpenings.reopenRefusal(closed, item.gate().refusal(), opening);
        store.appendDecision(c, history, fresh, "reopen:gate:" + item.gate().id() + ":" + answer.key());
        return new WorkItemTransitions.Outcome(409, REBOUND, fresh);
    }

    private WorkItemTransitions.Outcome proceed(Connection c, Answered answered) throws SQLException, java.io.IOException {
        WorkItemEvent item = answered.item();
        Resolution answer = answered.answer();
        boolean retry = answered.action() == Action.RETRY;
        var approved = retry ? WorkItemLifecycle.state(item, "waiting_approval", item.reason(), "GATE_RESOLVED",
                item.gate().resolve("APPROVED", answer.resolver(), answer.key(), answer.note()), item.progress().reserve(false))
                : WorkStepLifecycle.deliverAccepted(item, answer.resolver(), answer.key(), answer.note());
        List<EventEnvelope> history = answered.history();
        WorkItemEvent next = transitions.enterPrepared(c, history, approved, retry, clock.now(), WorkItemTransitions.entryMode(history), WorkArtifacts.Evidence.absent());
        if (!"active".equals(next.workflowStatus())) return new WorkItemTransitions.Outcome(409, next.reason(), item);
        store.appendDecision(c, history, approved, "gate-answer:" + item.gate().id() + ":" + answer.key());
        return decided(c, new Answered(store.history(item.workItemId()), answer, answered.action(), answered.observed()), next);
    }

    private WorkItemTransitions.Outcome decided(Connection c, Answered answered, WorkItemEvent next) throws SQLException, java.io.IOException {
        String cause = "gate:" + answered.answer().gateId() + ":" + answered.answer().key();
        WorkItemEvent applied = transitions.decide(c, new WorkItemTransitions.Decision(answered.history(), next, cause));
        return new WorkItemTransitions.Outcome(200, applied.reason(), applied);
    }
}
