package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.work.WorkItemTransitions.Outcome;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/** Reuse only registered generated drafts. A branch recorded at build claim is not proof of publication. */
final class WorkPlanRestart {
    private WorkPlanRestart() {}

    static String publicationRefusal(Connection c, List<EventEnvelope> history) throws SQLException {
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        WorkExecution execution = item.progress().execution();
        if (execution != null && execution.pullRequest() != null) {
            if (!List.of("review", "land").contains(item.phase()) || WorkItemTransitions.entryMode(history).fixesPullRequest())
                return "resume_choice_not_supported";
            // A takeover refuses unsent effects. A proposal still in flight cannot authorize closure.
            try (var ps = c.prepareStatement("""
                    SELECT count(*) FILTER (WHERE state='delivered' AND run_id=?),
                           count(*) FILTER (WHERE state NOT IN ('delivered','refused'))
                      FROM work_delivery_effect WHERE work_item_id=? AND generation=?
                    """)) {
                ps.setString(1, execution.runId());
                ps.setString(2, item.workItemId());
                ps.setLong(3, item.generation());
                try (var rows = ps.executeQuery()) {
                    rows.next();
                    return rows.getLong(1) == 1 && rows.getLong(2) == 0 ? null : "publication_unconfirmed";
                }
            }
        }
        if (!beforePublication(item) || WorkItemTransitions.entryMode(history).fixesPullRequest())
            return "resume_choice_not_supported";
        // Only an applied closure discharges an earlier generation's publication evidence.
        var closed = new java.util.HashMap<Long, Long>();
        try (var ps = c.prepareStatement("""
                SELECT generation,pr_number FROM work_restart_close WHERE work_item_id=? AND state='applied'
                """)) {
            ps.setString(1, item.workItemId());
            try (var rows = ps.executeQuery()) {
                while (rows.next()) closed.put(rows.getLong(1), rows.getLong(2));
            }
        }
        for (WorkItemEvent event : WorkItemTransitions.facts(history)) {
            WorkExecution prior = event.progress().execution();
            if (prior != null && prior.pullRequest() != null
                    && !Long.valueOf(prior.pullRequest().number()).equals(closed.get(event.generation())))
                return "publication_unconfirmed";
        }
        // A refused proposal can still have reached the forge.
        try (var statement = c.prepareStatement("""
                SELECT 1 FROM work_delivery_effect d WHERE d.work_item_id=? AND NOT EXISTS (
                    SELECT 1 FROM work_restart_close r WHERE r.work_item_id=d.work_item_id
                    AND r.generation=d.generation AND r.state='applied')
                """)) {
            statement.setString(1, item.workItemId());
            try (var rows = statement.executeQuery()) {
                if (rows.next()) return "publication_unconfirmed";
            }
        }
        return null;
    }

    /** A prepared item with no pull request yet, whose publication cannot have begun: that starts in deliver. */
    private static boolean beforePublication(WorkItemEvent item) {
        WorkExecution execution = item.progress().execution();
        return List.of("build", "verify").contains(item.phase()) && item.preparation() != null
                && (execution == null || execution.pullRequest() == null);
    }

    static String draftRefusal(WorkItemEvent item) {
        WorkDraft draft = item.draft();
        WorkPreparation prepared = item.preparation();
        if (prepared == null || item.steps() == null) return "approved_draft_missing";
        if (item.control() != null && item.control().build() != null
                && item.control().build().generation() == item.generation()
                && !prepared.binding().equals(item.control().build().preparationBinding()))
            return "approved_draft_missing";
        if (draft == null || !draft.specificationApproved() || !draft.planApproved()
                || !draft.specification().equals(prepared.specification()) || !draft.plan().equals(prepared.plan())
                || !draft.specification().location().ref().equals(item.issue().ref())
                || !draft.plan().location().ref().equals(item.issue().ref())
                || !draft.baseCommit().equals(prepared.baseCommit())
                || prepared.bindingVersion() != WorkPreparation.STEPS_BINDING
                || !("system:draft@" + draft.setupRevision()).equals(prepared.registeredBy()))
            return "approved_draft_missing";
        return null;
    }

    /** Run before reserving a close and again before consuming it. */
    static String validate(Connection c, List<EventEnvelope> history, ResumeOptions.Choice choice,
                           WorkItemTransitions transitions) throws SQLException, IOException {
        String refusal = publicationRefusal(c, history);
        if (refusal != null) return refusal;
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        if (choice == ResumeOptions.Choice.START_OVER) {
            for (String phase : List.of("spec", "plan"))
                if (!transitions.capability.available(item, phase)) return phase + "_capability_unavailable";
            return null;
        }
        refusal = draftRefusal(item);
        if (refusal != null) return refusal;
        for (var artifact : List.of(item.draft().specification(), item.draft().plan())) {
            var digest = transitions.storedArtifacts.read(c, item.workItemId(), artifact.storedId()).map(WorkPreparation::digest);
            if (digest.isEmpty()) return "artifacts_unavailable";
            if (!artifact.sha256().equals(digest.orElseThrow())) return "artifacts_changed";
        }
        return transitions.capability.available(item, "build") ? null : "build_capability_unavailable";
    }

    static Outcome apply(Connection c, List<EventEnvelope> history, WorkResumeDecision command,
                         WorkItemTransitions transitions) throws SQLException, IOException {
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        var observed = command.checked().observation();
        BuildDefaults.Defaults setup = transitions.defaults.get(c, item.repositoryId(), false);
        String head = command.checked().preview().targets().configuredBase().head();
        WorkDraft old = item.draft();
        WorkDraft draft = new WorkDraft(old.mode(), old.specification(), old.plan(), 0, 0, true, false, head, setup.revision());
        WorkPreparation preparation = WorkDraftRegistration.preparation(draft, setup, transitions.defaults.checkImages(setup))
                .withAgentInternet(item.preparation().agentInternet());
        WorkControl control = command.restartControl(item).withBuildStart(item.generation() + 1, null);
        WorkProgress progress = item.progress().supersedeAttempt().reserve(false).withSteps(0).withExecution(null);
        WorkItemEvent resumed = new WorkItemEvent(item.workItemId(), item.sourceId(), item.repositoryId(), item.issue(),
                item.generation() + 1, observed.policy().revision(), item.admittedProfile(), item.admittedModes(),
                WorkItemTransitions.authority(observed.source()), transitions.select(observed, item), "plan", "awaiting_input",
                "resume_back_to_plan", item.admittedLimits(), "OPERATOR_RESUMED", null, progress, preparation, control,
                draft, item.steps().restarted(), item.raise());
        UUID decision = UUID.randomUUID();
        String cause = "operator-resume:BACK_TO_PLAN:" + decision;
        WorkRunHoldOutbox.holdRunsOf(c, item.workItemId());
        transitions.store.appendDecision(c, history, resumed, cause);
        history = transitions.store.history(item.workItemId());
        WorkItemEvent gate = WorkGateOpenings.approvalGate(resumed, resumed,
                new WorkItemLifecycle.GateOpening(history.size(), transitions.clock.now(), decision));
        transitions.store.appendDecision(c, history, gate, cause + ":plan");
        return new Outcome(200, gate.reason(), gate);
    }
}
