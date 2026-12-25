package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.WorkControl;
import dev.codespire.contract.work.WorkDraftLifecycle;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.orchestrator.work.WorkItemControl.ResumeRequest;
import dev.codespire.orchestrator.work.WorkItemTransitions.Observation;
import dev.codespire.orchestrator.work.WorkItemTransitions.Outcome;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/** A submitted choice and the evidence read again for this command. Apply only under the item lock. */
record WorkResumeDecision(String subject, ResumeRequest request, WorkResumePreview.Checked checked) {
    WorkResumeDecision {
        if (subject == null || subject.isBlank()) throw new jakarta.ws.rs.ForbiddenException();
    }

    Outcome apply(String id, WorkItemTransitions transitions) {
        return transitions.resumeLocks.run(id, checked, (c, history, item) -> {
            Outcome refused = refusal(c, history, transitions.store);
            if (refused != null) return refused;
            if (request.choice() != ResumeOptions.Choice.CONTINUE) {
                String reason = WorkPlanRestart.validate(c, history, request.choice(), transitions);
                if (reason != null) return new Outcome(409, reason, item);
            }
            Outcome reserved = transitions.closures.reserve(c, item, this);
            if (reserved != null) return reserved;
            Outcome result = append(c, history, transitions);
            if (result.status() == 200) WorkRestartClosure.applied(c, item, this);
            return result;
        });
    }

    Outcome refusal(Connection connection, List<EventEnvelope> history, WorkItemStore store) throws SQLException {
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        WorkResumePreview.Preview preview = checked.preview();
        if (history.size() != request.expectedRevision() || history.size() != preview.revision()
                || !history.getLast().eventId().equals(checked.eventId()))
            return new Outcome(409, "work_item_changed", item);
        if (!"suspended".equals(item.workflowStatus()) || !item.phase().equals(preview.phase()))
            return new Outcome(409, "resume_requires_suspended_item", item);
        Outcome refused = WorkReadmission.resumeRefusal(connection, history, item, request.choice());
        if (refused != null) return refused;
        ResumeOptions.Option option = preview.choices().stream()
                .filter(o -> o.choice() == request.choice()).findFirst().orElseThrow();
        if (!option.isAvailable()) return new Outcome(409, option.refusals().getFirst(), item);
        if (!request.binding().equals(preview.binding())) return new Outcome(409, "resume_preview_changed", item);
        if (request.choice() == ResumeOptions.Choice.BACK_TO_PLAN || request.choice() == ResumeOptions.Choice.START_OVER)
            return null;
        if (request.choice() != ResumeOptions.Choice.CONTINUE || (!"review".equals(item.phase()) && !"land".equals(item.phase()) && preview.retry() == null && checked.fix() == null))
            return new Outcome(409, "resume_choice_not_supported", item);
        if (preview.retry() != null && !store.retry(connection, item).equals(preview.retry()))
            return new Outcome(409, "resume_preview_changed", item);
        return null;
    }

    Outcome append(Connection c, List<EventEnvelope> history, WorkItemTransitions transitions)
            throws SQLException, java.io.IOException {
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        if (request.choice() == ResumeOptions.Choice.BACK_TO_PLAN)
            return WorkPlanRestart.apply(c, history, this, transitions);
        if (request.choice() == ResumeOptions.Choice.START_OVER) {
            Observation observed = checked.observation();
            WorkItemEvent current = item.decision(observed.policy().revision(), WorkItemTransitions.authority(observed.source()),
                    transitions.select(observed, item), item.phase(), item.workflowStatus(), item.reason(), item.milestone(),
                    item.gate(), item.progress());
            WorkItemEvent fresh = WorkDraftLifecycle.startOver(current, restartControl(item));
            WorkRunHoldOutbox.holdRunsOf(c, item.workItemId());
            return transitions.enterRegenerated(c, history, fresh, "operator-resume:START_OVER:" + UUID.randomUUID());
        }
        WorkItemEvent resumed = continued(item, transitions);
        if ("land".equals(item.phase()) && !transitions.capability.explicitLand(resumed))
            return new Outcome(409, "land_capability_unavailable", item);
        if (!"land".equals(resumed.phase()) && !transitions.capability.available(resumed, resumed.phase()))
            return new Outcome(409, resumed.phase() + "_capability_unavailable", item);
        if (checked.fix() != null) {
            String reason = transitions.fixResume.claim(c, history, checked);
            if (reason != null) return new Outcome(409, reason, item);
        }
        UUID decision = UUID.randomUUID();
        String cause = "operator-resume:" + request.choice() + ":" + decision;
        transitions.store.appendDecision(c, history, resumed, cause);
        history = transitions.store.history(resumed.workItemId());
        WorkItemEvent next = "land".equals(resumed.phase())
                ? WorkLandTransitions.enterContinued(resumed, history, false, transitions.clock.now(), true)
                : WorkItemLifecycle.enter(resumed, resumed, history.size(), false, transitions.clock.now(), true,
                        decision, WorkItemTransitions.entryMode(history));
        transitions.store.appendDecision(c, history, next, cause + ":" + resumed.phase());
        return new Outcome(200, next.reason(), next);
    }

    WorkControl restartControl(WorkItemEvent item) {
        return new WorkControl(null, null, null, null, null, subject, request.note(),
                checked.preview().targets().configuredBase().head(), item.control() == null ? null : item.control().trackerActor());
    }

    private WorkItemEvent continued(WorkItemEvent item, WorkItemTransitions transitions) {
        Observation observed = checked.observation();
        if ("build".equals(item.phase())) {
            WorkStepAssembly.Retry retry = checked.preview().retry();
            String start = retry == null ? checked.preview().targets().workBranch().head() : retry.head();
            return item.decision(observed.policy().revision(), WorkItemTransitions.authority(observed.source()),
                    transitions.select(observed, item), "build", "awaiting_input", "resume_continue", "OPERATOR_RESUMED",
                    null, item.progress().supersedeBuild()).controlled(item.control().action(subject, request.note(),
                            start).withBuildStart(item.generation(), retry == null ? null : retry.checkpointRun()));
        }
        String head = checked.preview().targets().workBranch().head();
        WorkExecution prior = item.progress().execution();
        boolean same = head.equals(prior.head());
        boolean land = "land".equals(item.phase()) && same && prior.reviewId() != null;
        WorkExecution execution = land ? prior : new WorkExecution(prior.runId(), prior.build(), head,
                same ? prior.verificationAttempt() : null, same ? prior.verification() : null,
                prior.pullRequest(), null, null, same ? prior.acceptance() : null);
        // V87 permits one started attempt per phase and generation. Retire the interrupted review or land
        // in the audit event before starting its replacement, without recording another charge.
        WorkProgress progress = item.progress();
        if (item.phase().equals(progress.attemptPhase()) && "started".equals(progress.attemptState()))
            progress = progress.finish(0, 0, 0);
        return item.decision(observed.policy().revision(), WorkItemTransitions.authority(observed.source()),
                transitions.select(observed, item), land ? "land" : "review", "awaiting_input", "resume_continue", "OPERATOR_RESUMED",
                null, progress.withExecution(execution)).controlled(item.control().action(subject, request.note(), head));
    }
}
