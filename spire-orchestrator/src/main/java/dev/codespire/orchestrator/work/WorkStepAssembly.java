package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkSteps;
import dev.codespire.orchestrator.work.WorkStepTransitions.Dispatch;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import java.util.Map;
import java.util.Objects;

/**
 * Where a plan step's build starts and what its prompt says (M4 slice 3, §6.6, decisions 9, 11 and 14). The caller holds
 * the item lock. Starts, in order:
 * <ol>
 *   <li>this step's own failed checkpoint, when its verify did not pass, the checkpoint is readable and it was not
 *       recorded lost: a retry continues the step;</li>
 *   <li>otherwise the chain run, the newest earlier step whose run holds a bundle, but only while no run of this step
 *       reached ready: the run worker released the chain run's unit when the first one did;</li>
 *   <li>otherwise the base, when no earlier step holds a bundle (step 1, or only empty steps that started from the base).</li>
 * </ol>
 * A start from a checkpoint is required whenever a chain run exists: the step never falls back to the base (A2). With no
 * start left the step cannot be built again, and Retry is refused {@code step_checkpoint_lost}.
 */
@ApplicationScoped
public class WorkStepAssembly {
    static final String CHECKPOINT_LOST = "step_checkpoint_lost";

    @Inject WorkVerifyHistory verifyHistory;
    @Inject WorkStepSummaries summaries;

    /**
     * Where the step starts. {@code fromRunId} and {@code fromHead} are null for the base.
     *
     * @param failure the failure section of this step's last verify, or empty
     */
    public record Start(String fromRunId, String fromHead, boolean required, String failure) {}

    /** A one-based position and its only safe start. No verify output leaves the assembly. */
    public record Retry(int step, int total, String checkpointRun, String head, String refusal) {}

    static boolean ordinaryBuild(WorkItemEvent item) {
        return "build".equals(item.phase()) && item.preparation() != null
                && (item.progress().execution() == null || item.progress().execution().pullRequest() == null);
    }

    Retry retry(Connection c, WorkItemEvent item) throws SQLException {
        WorkSteps steps = item.steps();
        int step = steps == null ? 1 : steps.index() + 1;
        int total = steps == null ? 1 : steps.total();
        if (step > total) return new Retry(step, total, null, null, "no_interrupted_step");
        Map<String, Dispatch> runs = WorkStepTransitions.dispatches(c, item);
        if (!WorkStepTransitions.validPrefix(item, runs))
            return new Retry(step, total, null, null, "step_chain_mismatch");
        Start selected;
        try {
            selected = candidate(c, item);
        } catch (IllegalStateException unreadable) {
            return new Retry(step, total, null, null, "checkpoint_unconfirmed");
        }
        if (selected == null) return new Retry(step, total, null, null, CHECKPOINT_LOST);
        String run = selected.fromRunId();
        if (run == null) return new Retry(step, total, null, item.preparation().baseCommit(), null);
        if (!parked(steps, selected, runs)) return new Retry(step, total, null, null, "checkpoint_unconfirmed");
        return new Retry(step, total, run, selected.fromHead(), null);
    }

    private boolean parked(WorkSteps steps, Start start, Map<String, Dispatch> runs) {
        Dispatch dispatch = runs.get(start.fromRunId());
        if (dispatch == null || !dispatch.parked() || !start.fromHead().equals(dispatch.head())) return false;
        String bundle = steps == null ? null : steps.chainRun().map(s -> s.execution().runId()).orElse(null);
        if (start.fromRunId().equals(bundle)) return true; // Already checked in the completed prefix.
        return Objects.equals(dispatch.index(), steps == null ? null : steps.index())
                && WorkStepTransitions.descendsFrom(runs, dispatch, bundle);
    }

    private Start candidate(Connection c, WorkItemEvent item) throws SQLException {
        if (item.steps() != null) return start(c, item).orElse(null);
        return verifyHistory.lastNotPassed(c, item.workItemId(), item.generation())
                .filter(p -> WorkVerifyHistory.checkpointReadable(p.verification()))
                .map(p -> new Start(p.runId(), p.head(), true, ""))
                .orElse(new Start(null, null, false, ""));
    }

    /** The current step's build: its index, prompt and start. */
    public record Step(int index, String prompt, Start start) {}

    /**
     * Whether this item's next build outside a land fix is a plan step: a cursor still running. A land fix after the plan
     * is no step (decision 12); its caller asks {@link #landFixPrompt} instead.
     */
    public static boolean buildsStep(WorkItemEvent item) {
        return item.steps() != null && !item.steps().done();
    }

    /** A land fix may only treat steps in the delivered prefix as already built. */
    public static String landFixPrompt(WorkArtifacts.Evidence evidence, WorkSteps steps) {
        return StepPrompts.landFix(evidence.specification(), evidence.steps().subList(0, steps.index()));
    }

    /** The step this item builds next, with its prompt from the stored artifacts. */
    public Step step(Connection c, WorkItemEvent item, WorkArtifacts.Evidence evidence) throws SQLException {
        WorkSteps steps = item.steps();
        var gate = item.gate();
        boolean retry = gate != null && gate.refusal() != null && "APPROVED".equals(gate.state())
                && gate.generation() == item.generation() && gate.refusal().step() == steps.index() + 1;
        Start start = (retry ? refusalStart(c, item) : start(c, item)).orElseThrow(() -> new IllegalStateException(CHECKPOINT_LOST));
        String prompt = StepPrompts.prompt(new StepPrompts.Input(evidence.specification(), evidence.steps(), steps.index(),
                summaries.list(c, item.workItemId(), item.generation()), start.failure()), PromptPaths.forItem(item));
        return new Step(steps.index(), prompt, start);
    }

    /** Check the refused dispatch against the accepted chain at review, resolution and dispatch.
     * Only the worker can finally prove the bundle readable. */
    Optional<Start> refusalStart(Connection c, WorkItemEvent item) throws SQLException {
        return refusalCheckpoint(c, item).map(start -> new Start(start.fromRunId(), start.fromHead(), start.required(),
                StepPrompts.exclusions(item.gate().refusal())));
    }

    /** Delivery needs the held chain even when retry feedback would exceed the prompt limit. */
    Optional<Start> refusalCheckpoint(Connection c, WorkItemEvent item) throws SQLException {
        var refusal = item.gate().refusal();
        WorkSteps steps = item.steps();
        var chain = steps.chainRun().map(WorkSteps.StepResult::execution);
        String run = chain.map(execution -> execution.runId()).orElse(null);
        String head = steps.startHead(item.preparation().baseCommit());
        if (run != null && (steps.lost().contains(run) || !head.equals(chain.orElseThrow().head())
                || verifyHistory.readyAtCurrentStep(c, item))) return Optional.empty();
        try (var ps = c.prepareStatement("""
                SELECT e.required_start_run_id, e.required_start_head, r.status, r.checkpoint_head
                FROM work_run_effect e LEFT JOIN factory_run r ON r.run_id=e.required_start_run_id
                    AND r.work_item_id=e.work_item_id
                    AND EXISTS (SELECT 1 FROM work_run_effect prior WHERE prior.run_id=r.run_id
                        AND prior.work_item_id=e.work_item_id AND prior.generation=e.generation
                        AND prior.preparation_binding=e.preparation_binding AND prior.ready_processed AND prior.ready_payload IS NOT NULL
                        AND prior.result_payload IS NULL)
                    AND NOT EXISTS (SELECT 1 FROM work_run_hold_outbox h WHERE h.run_id=r.run_id)
                WHERE e.run_id=? AND e.attempt_id=? AND e.work_item_id=? AND e.generation=? AND e.preparation_binding=?
                """)) {
            ps.setString(1, refusal.runId());
            ps.setObject(2, refusal.attemptId());
            ps.setString(3, item.workItemId());
            ps.setLong(4, item.generation());
            ps.setString(5, item.preparation().binding());
            try (var rs = ps.executeQuery()) {
                if (!rs.next()) return Optional.empty();
                if (run == null) {
                    if (rs.getString(1) != null || rs.getString(2) != null) return Optional.empty();
                } else if (!run.equals(rs.getString(1)) || !head.equals(rs.getString(2))
                        || !"awaiting_delivery".equals(rs.getString(3)) || !head.equals(rs.getString(4)))
                    return Optional.empty();
            }
        }
        return Optional.of(new Start(run, run == null ? null : head, run != null, ""));
    }

    /** Where the current step starts, or empty when none is left (decision 11). */
    Optional<Start> start(Connection c, WorkItemEvent item) throws SQLException {
        WorkSteps steps = item.steps();
        Optional<WorkVerifyHistory.Previous> mine = verifyHistory.lastNotPassedAtCurrentStep(c, item);
        boolean isMineReadable = mine.isPresent() && verifyHistory.canStartFrom(c, mine.orElseThrow());
        String failure = mine.map(WorkVerifyHistory.Previous::verification).map(failed -> isMineReadable
                ? WorkVerifyHistory.continuingPromptSection(failed) : WorkVerifyHistory.freshPromptSection(failed)).orElse("");
        Optional<WorkSteps.StepResult> chain = steps.chainRun();
        if (isMineReadable && !steps.lost().contains(mine.orElseThrow().runId()))
            return Optional.of(new Start(mine.orElseThrow().runId(), mine.orElseThrow().head(), chain.isPresent(), failure));
        if (chain.isEmpty()) return Optional.of(new Start(null, null, false, failure));
        String chainRun = chain.orElseThrow().execution().runId();
        if (steps.lost().contains(chainRun) || verifyHistory.readyAtCurrentStep(c, item))
            return Optional.empty();
        return Optional.of(new Start(chainRun, chain.orElseThrow().execution().head(), true, ""));
    }

    /**
     * Why Retry build may not answer this item's verify gate; null when it may. Only a plan step whose start is gone is
     * refused, before anything is decided or dispatched, so the gate stays open with Stop (decision 11).
     */
    String retryRefusal(Connection c, List<EventEnvelope> history) throws SQLException {
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        if (WorkItemTransitions.entryMode(history).fixesPullRequest() || !buildsStep(item)) return null;
        return start(c, item).isPresent() ? null : CHECKPOINT_LOST;
    }
}
