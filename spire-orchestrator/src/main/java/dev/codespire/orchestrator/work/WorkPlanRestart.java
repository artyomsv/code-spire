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
        if (!WorkStepAssembly.ordinaryBuild(item) || WorkItemTransitions.entryMode(history).fixesPullRequest())
            return "resume_choice_not_supported";
        if (WorkItemTransitions.facts(history).stream().anyMatch(event -> event.progress().execution() != null
                && event.progress().execution().pullRequest() != null)) return "publication_unconfirmed";
        // A refused proposal can still have reached the forge. Require no delivery attempt at all.
        try (var statement = c.prepareStatement("SELECT 1 FROM work_delivery_effect WHERE work_item_id=?")) {
            statement.setString(1, item.workItemId());
            try (var rows = statement.executeQuery()) {
                if (rows.next()) return "publication_unconfirmed";
            }
        }
        return null;
    }

    static String draftRefusal(WorkItemEvent item) {
        WorkDraft draft = item.draft();
        WorkPreparation prepared = item.preparation();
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

    static Outcome apply(Connection c, List<EventEnvelope> history, WorkResumeDecision command,
                         WorkItemTransitions transitions) throws SQLException, IOException {
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        String refusal = publicationRefusal(c, history);
        if (refusal == null) refusal = draftRefusal(item);
        if (refusal != null) return new Outcome(409, refusal, item);
        for (var artifact : List.of(item.draft().specification(), item.draft().plan())) {
            var digest = transitions.storedArtifacts.read(c, item.workItemId(), artifact.storedId()).map(WorkPreparation::digest);
            if (digest.isEmpty()) return new Outcome(409, "artifacts_unavailable", item);
            if (!artifact.sha256().equals(digest.get())) return new Outcome(409, "artifacts_changed", item);
        }
        if (!transitions.capability.available(item, "build")) return new Outcome(409, "build_capability_unavailable", item);
        var observed = command.checked().observation();
        BuildDefaults.Defaults setup = transitions.defaults.get(c, item.repositoryId(), false);
        String head = command.checked().preview().targets().configuredBase().head();
        WorkDraft old = item.draft();
        WorkDraft draft = new WorkDraft(old.mode(), old.specification(), old.plan(), 0, 0, true, false, head, setup.revision());
        WorkPreparation preparation = WorkDraftRegistration.preparation(draft, setup)
                .withAgentInternet(item.preparation().agentInternet());
        WorkControl control = command.restartControl(item).withBuildStart(item.generation() + 1, null);
        WorkProgress progress = item.progress().supersedeBuild().reserve(false).withSteps(0).withExecution(null);
        WorkItemEvent resumed = new WorkItemEvent(item.workItemId(), item.sourceId(), item.repositoryId(), item.issue(),
                item.generation() + 1, observed.policy().revision(), item.admittedProfile(), item.admittedModes(),
                WorkItemTransitions.authority(observed.source()), transitions.select(observed, item), "plan", "awaiting_input",
                "resume_back_to_plan", item.admittedLimits(), "OPERATOR_RESUMED", null, progress, preparation, control,
                draft, item.steps().restarted());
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
