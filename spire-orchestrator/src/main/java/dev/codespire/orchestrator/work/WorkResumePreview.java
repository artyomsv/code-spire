package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.BuildDefaults;
import dev.codespire.orchestrator.work.WorkItemTransitions.Observation;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.WebApplicationException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import javax.sql.DataSource;

/** No decisions, claims or locks. The binding describes a snapshot, never authority to execute. */
@ApplicationScoped
public class WorkResumePreview {
    @Inject WorkRestartClosure closures;
    @Inject WorkItemStore store;
    @Inject WorkFixResume fixes;
    @Inject WorkItemTransitions transitions;
    @Inject WorkPhaseCapability capability;
    @Inject BuildSetupChecks checks;
    @Inject BuildDefaults defaults;
    @Inject ResumeTargets targets;
    @Inject WorkDeliveryStores stores;
    @Inject DataSource dataSource;
    @Inject ObjectMapper mapper;

    /** Repairs are counted apart from the plan's build runs. */
    public record Repairs(long spent, long maximum) {}

    public record Preview(long revision, String binding, String phase, long generation, ResumeTargets.Targets targets,
                          ResumeBudget runs, WorkStepAssembly.Retry retry, String costNote, List<ResumeOptions.Option> choices, ResumeOptions.Choice reservedRestart, String closeState, Repairs repairs) {}

    public Preview preview(String id) {
        return observe(id).preview();
    }

    record Checked(Preview preview, Observation observation, long setupRevision, java.util.UUID eventId, WorkFixResume.Evidence fix, WorkRestartClosure.Evidence closure) {}

    Checked observe(String id) {
        List<EventEnvelope> history = history(id);
        if (history.isEmpty()) throw new NotFoundException();
        List<WorkItemEvent> facts = WorkItemTransitions.facts(history);
        WorkItemEvent item = facts.getLast();
        if (!"suspended".equals(item.workflowStatus())) throw conflict("resume_requires_suspended_item");
        Observation observed = transitions.observe(item);
        WorkItemEvent checked = checked(item, observed);
        BuildDefaults.Defaults setup = defaults.get(item.repositoryId());
        WorkItemLifecycle.EntryMode mode = WorkStepLifecycle.entryMode(facts);
        ResumeTargets.Targets target = targets.read(item, setup.baseBranch(), observed.source());
        WorkRestartClosure.Evidence closure = closures.inspect(item, observed.source(), target);
        WorkStepAssembly.Retry retry = mode.fixesPullRequest() ? null : retry(checked);
        WorkFixResume.Evidence fix = "build".equals(item.phase()) && mode.fixesPullRequest()
                ? fix(history, new WorkFixResume.Input(observed, target)) : null;
        String buildFailure = checks.refusal(setup);
        String draftFailure = buildFailure != null ? buildFailure : checks.draftRefusal(setup);
        ResumeOptions.Evidence evidence = new ResumeOptions.Evidence(target, fix,
                observed.artifacts(), retry, buildFailure, draftFailure, capabilities(checked),
                refusals(history, observed), WorkReviewFixLifecycle.holdsPullRequest(facts) ? "readmission_review_fix_pending" : null,
                publicationRefusal(history, closure), closure);
        ResumeOptions options = new ResumeOptions(checked, mode, evidence);
        List<ResumeOptions.Option> choices = options.choices();
        String binding = binding(history.getLast(), observed, new Snapshot(setup.revision(), evidence.targets(), retry, fix, choices, closure));
        if (history(id).size() != history.size()) throw conflict("work_item_changed");
        return new Checked(new Preview(history.size(), binding, item.phase(), item.generation(), evidence.targets(), options.budget(), retry,
                "Plan retries use build runs. Pull request fixes use repairs (" + checked.progress().repairs() + " of " + checked.maxRepairs() + " spent). Both counts carry across generations.", choices,
                closure.pending() == null ? null : closure.pending().choice(),
                closure.closeState(), new Repairs(checked.progress().repairs(), checked.maxRepairs())), observed, setup.revision(), history.getLast().eventId(), fix, closure);
    }

    private String publicationRefusal(List<EventEnvelope> history, WorkRestartClosure.Evidence closure) {
        try (Connection c = dataSource.getConnection()) {
            String reason = WorkPlanRestart.publicationRefusal(c, history);
            if (reason != null || closure.target() == null) return reason;
            return WorkRestartClosure.competing(c, (WorkItemEvent) history.getLast().payload(), closure.target());
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    private WorkStepAssembly.Retry retry(WorkItemEvent checked) {
        if (!WorkStepAssembly.ordinaryBuild(checked)) return null;
        WorkStepAssembly.Retry retry;
        try (Connection c = dataSource.getConnection()) {
            retry = store.retry(c, checked);
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
        return stores.checkpointAvailable(retry.checkpointRun()) ? retry
                : new WorkStepAssembly.Retry(retry.step(), retry.total(), null, null, "checkpoint_unconfirmed");
    }

    private WorkFixResume.Evidence fix(List<EventEnvelope> history, WorkFixResume.Input input) {
        try (Connection c = dataSource.getConnection()) {
            return fixes.read(c, history, input);
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
    }

    private WorkItemEvent checked(WorkItemEvent item, Observation observed) {
        WorkPolicy.Selection policy = transitions.select(observed, item);
        return item.decision(observed.policy().revision(), WorkItemTransitions.authority(observed.source()), policy,
                item.phase(), item.workflowStatus(), item.reason(), item.milestone(), item.gate(), item.progress());
    }

    private List<String> refusals(List<EventEnvelope> history, Observation observed) {
        WorkItemEvent item = (WorkItemEvent) history.getLast().payload();
        List<String> reasons = new ArrayList<>();
        if (observed.evidence().failure() != null) reasons.add(observed.evidence().failure());
        else if (observed.evidence().ticketDigest() == null) reasons.add("tracker_changed_during_read");
        if (!item.repositoryId().equals(observed.source().repositoryId())) reasons.add("repository_changed");
        if (item.authority() == null || !item.authority().sameDecisionAuthority(WorkItemTransitions.authority(observed.source())))
            reasons.add("resume_authority_changed");
        var facts = WorkItemTransitions.facts(history);
        if (WorkReviewFixLifecycle.holdsPullRequest(facts) && !WorkReviewFixLifecycle.interruptedBuild(facts)
                && !WorkReviewFixLifecycle.publishedReview(facts)) reasons.add("readmission_review_fix_pending");
        if (WorkReadmission.landed(history, item)) reasons.add("readmission_landed");
        try (Connection connection = dataSource.getConnection()) {
            if ("land".equals(item.phase()) && !WorkLandReads.owned(item, observed.source()))
                reasons.add(WorkLandGateAnswers.OWNERSHIP_UNCONFIRMED);
            if (WorkReadmission.publicationUnconfirmed(connection, item)) reasons.add("readmission_publication_unconfirmed");
            if (WorkReadmission.mergeUnconfirmed(connection, item)) reasons.add("readmission_merge_unconfirmed");
        } catch (SQLException failure) {
            throw WorkSourceRegistry.database(failure);
        }
        return List.copyOf(reasons);
    }

    private Set<String> capabilities(WorkItemEvent item) {
        Set<String> available = new TreeSet<>();
        for (String phase : List.of("spec", "plan", "build", "review", "land")) {
            if (available(item, phase)) available.add(phase);
        }
        return Set.copyOf(available);
    }

    private boolean available(WorkItemEvent item, String phase) {
        try {
            if ("land".equals(phase) && "land".equals(item.phase())) return capability.explicitLand(item);
            return capability.available(item, phase);
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    private record Snapshot(long setupRevision, ResumeTargets.Targets targets, WorkStepAssembly.Retry retry, WorkFixResume.Evidence fix, List<ResumeOptions.Option> choices, WorkRestartClosure.Evidence closure) {}

    /** The immutable event binds the preparation, cursor, attempts and spend. Only digests leave this service. */
    private String binding(EventEnvelope event, Observation observed, Snapshot snapshot) {
        try {
            return WorkPreparation.digest(mapper.writeValueAsString(List.of("resume-v1", event.streamId(), event.eventId(),
                    WorkItemTransitions.authority(observed.source()), observed.policy().revision(), observed.evidence().resumeFacts(), snapshot)));
        } catch (JsonProcessingException failure) {
            throw new IllegalStateException("Cannot bind resume evidence", failure);
        }
    }

    private List<EventEnvelope> history(String id) {
        try {
            return store.history(id);
        } catch (IllegalArgumentException invalid) {
            throw new NotFoundException();
        }
    }

    private static WebApplicationException conflict(String reason) {
        return new WebApplicationException(jakarta.ws.rs.core.Response.status(409)
                .entity(java.util.Map.of("reason", reason)).build());
    }
}
