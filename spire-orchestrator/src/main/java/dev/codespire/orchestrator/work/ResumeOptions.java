package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.work.ResumeTargets.Targets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Pure decision inputs. A command must recompute these from fresh observations before acting. */
public final class ResumeOptions {
    public enum Choice { CONTINUE, BACK_TO_PLAN, START_OVER }

    public record Option(Choice choice, String label, long generation, String consequence, String startHead,
                         ResumeBudget.Cost builds, List<String> refusals, List<ResumeEffects.Effect> effects) {
        @com.fasterxml.jackson.annotation.JsonProperty("available")
        public boolean isAvailable() {
            return refusals.isEmpty();
        }
    }

    record Evidence(Targets targets, WorkFixResume.Evidence fix, WorkArtifacts.Evidence artifacts, WorkStepAssembly.Retry retry, String setupFailure, String draftSetupFailure,
                    Set<String> capabilities, List<String> common, String restartHold, String publicationRefusal, WorkRestartClosure.Evidence closure) {}

    private final WorkItemEvent item;
    private final WorkItemLifecycle.EntryMode mode;
    private final Evidence evidence;
    private final ResumeBudget budget;
    private final int total;

    ResumeOptions(WorkItemEvent item, WorkItemLifecycle.EntryMode mode, Evidence evidence) {
        this.item = item;
        this.mode = mode;
        this.evidence = evidence;
        budget = ResumeBudget.of(item.progress(), item.policy().limits());
        total = item.steps() == null ? evidence.artifacts().steps().size() : item.steps().total();
    }

    ResumeBudget budget() {
        return budget;
    }

    List<Option> choices() {
        return List.of(evaluate(Choice.CONTINUE), evaluate(Choice.BACK_TO_PLAN), evaluate(Choice.START_OVER));
    }

    /** Command validation uses this same choice and its refusal list after rechecking the inputs. */
    Option evaluate(Choice choice) {
        return switch (choice) {
            case CONTINUE -> continuation();
            case BACK_TO_PLAN, START_OVER -> restart(choice);
        };
    }

    private Option continuation() {
        List<String> reasons = common();
        if (evidence.closure().pending() != null) reasons.add("restart_close_pending");
        add(reasons, evidence.targets().refusal());
        String phase = item.phase();
        if (!"review".equals(phase) && !"land".equals(phase) && evidence.retry() == null && evidence.fix() == null) reasons.add("resume_choice_not_supported");
        if (evidence.fix() != null) add(reasons, evidence.fix().refusal());
        if (evidence.retry() != null) {
            add(reasons, evidence.restartHold());
            add(reasons, evidence.retry().refusal());
        }
        if ("land".equals(phase) && needsReview()) requirePhase(reasons, "review");
        if ("review".equals(phase) || "land".equals(phase)) {
            if (item.steps() != null && !item.steps().done()) reasons.add("plan_steps_incomplete");
        }
        boolean repair = mode.fixesPullRequest() && "build".equals(phase);
        ResumeBudget.Cost cost = budget.continuing(phase, item.steps(), mode, item.repairsLeft());
        if (!Set.of("build", "land", "review").contains(phase)) reasons.add("unsupported_resume_phase");
        else requirePhase(reasons, phase);
        WorkProgress progress = item.progress();
        add(reasons, repair
                ? item.repairLimitReached()
                : progress.limitReached(item.policy().limits(), phase));
        requireArtifacts(reasons);
        if ("build".equals(phase) && !mode.fixesPullRequest()) requireStepLimit(reasons);
        if (!repair) add(reasons, cost.refusal());
        String head = continuationHead(reasons);
        return new Option(Choice.CONTINUE, "Continue", item.generation(), description(), head, cost,
                List.copyOf(reasons), continuationEffects());
    }

    private boolean needsReview() {
        WorkExecution execution = item.progress().execution();
        return execution == null || execution.reviewId() == null
                || !execution.head().equals(evidence.targets().workBranch().head());
    }

    private List<ResumeEffects.Effect> continuationEffects() {
        if (evidence.fix() != null) return ResumeEffects.fixed(fixKind(), pullRequestState());
        return ResumeEffects.continued(pullRequestState(), switch (item.phase()) {
            case "review" -> decidesReview() ? ResumeEffects.Start.REVIEW_DECISION : ResumeEffects.Start.REVIEW;
            case "land" -> needsReview() ? ResumeEffects.Start.REVIEW_THEN_LAND : ResumeEffects.Start.LAND_DECISION;
            case "build" -> ResumeEffects.Start.BUILD;
            default -> ResumeEffects.Start.NOTHING;
        });
    }

    /** What the forge said. A state that could not be read counts as open, so that a restart still announces its close. */
    private ResumeEffects.PullRequest pullRequestState() {
        Targets targets = evidence.targets();
        if (targets.pullRequest() == null) return ResumeEffects.PullRequest.NONE;
        boolean isEnded = evidence.closure().confirmed() || "closed".equals(targets.pullRequestState())
                || "merged".equals(targets.pullRequestState());
        return isEnded ? ResumeEffects.PullRequest.CLOSED : ResumeEffects.PullRequest.OPEN;
    }

    private String fixKind() {
        return mode == WorkItemLifecycle.EntryMode.REVIEW_FIX ? "review" : "land";
    }

    private boolean decidesReview() {
        return "approve".equals(item.policy().effective().get(WorkPolicy.Phase.REVIEW));
    }

    private String description() {
        if (evidence.fix() != null) {
            String kind = fixKind();
            return "Keep this generation, approved drafts, completed steps and the open pull request. Retry the "
                    + kind + " fix using one repair (" + item.repairsLeft() + " remaining) with its original targets from the current branch tip. Skip old checkpoints. "
                    + "Verify and push to the same branch only if its head stays unchanged, then request review.";
        }
        String action = switch (item.phase()) {
            case "review" -> decidesReview()
                    ? "Open a new review decision before requesting fresh review." : "Request fresh review of the current head.";
            case "land" -> (needsReview() ? "Request fresh review first. " : "Keep the review of this head. ")
                    + "Open a new land decision. Continue does not merge.";
            case "build" -> "Retry only the interrupted build, then finish any remaining steps.";
            default -> "Continuation is unavailable for this phase.";
        };
        String target = evidence.targets().pullRequest() == null
                ? "The new attempt gets its own unpublished branch."
                : "Keep the branch and pull request open. Retain usable checkpoints and use the current branch head.";
        return "Keep this generation, approved drafts and completed steps. " + target + " " + action;
    }

    private String continuationHead(List<String> reasons) {
        Targets targets = evidence.targets();
        if (targets.pullRequest() != null) {
            if ("build".equals(item.phase()) && !mode.fixesPullRequest()) reasons.add("fix_context_missing");
            return targets.workBranch().head();
        }
        if (!"build".equals(item.phase()) || mode.fixesPullRequest()) {
            reasons.add("pull_request_missing");
            return null;
        }
        if (targets.preparedBase().head() == null) reasons.add("prepared_base_unavailable");
        else if (!targets.preparedBase().head().equals(targets.preparedCommit())) reasons.add("prepared_base_changed");
        return evidence.retry() == null ? null : evidence.retry().head();
    }

    private Option restart(Choice choice) {
        List<String> reasons = common();
        WorkRestartClosure.Evidence closure = evidence.closure();
        if (closure.pending() != null && closure.pending().choice() != choice) reasons.add("restart_close_pending");
        String targetFailure = evidence.targets().refusal();
        // Exact factory inspection is also available on forges without a land reader.
        if (!("pull_request_unavailable".equals(targetFailure) && closure.target() != null)
                && !("pull_request_not_open".equals(targetFailure) && closure.confirmed()
                    && "closed".equals(evidence.targets().pullRequestState()))) add(reasons, targetFailure);
        add(reasons, closure.refusal());
        add(reasons, evidence.publicationRefusal());
        if (choice == Choice.BACK_TO_PLAN && evidence.publicationRefusal() == null)
            add(reasons, WorkPlanRestart.draftRefusal(item));
        add(reasons, evidence.restartHold());
        add(reasons, choice == Choice.START_OVER ? evidence.draftSetupFailure() : evidence.setupFailure());
        requireMode(reasons, "intake");
        String head = evidence.targets().configuredBase().head();
        if (head == null) reasons.add("configured_base_unavailable");
        String consequences = restartDescription();
        if (choice == Choice.START_OVER) {
            if (item.draft() == null) reasons.add("regenerate_unavailable");
            // Refuse before the old pull request is closed: no plan of any size could be built.
            if (item.progress().planStepBound(item.policy().limits()) == 0)
                reasons.add(budget.remaining() == 0 ? "maxRunsPerItem" : "maxStepsPerPlan");
            requirePhase(reasons, "spec");
            requirePhase(reasons, "plan");
            return new Option(choice, "Start over", item.generation() + 1, consequences
                    + " Discard the old specification, plan and approvals. Draft both again from the current ticket under normal approval policy."
                    + " Drafting uses no builds. The new plan must fit the remaining runs.", head, budget.unknown(), List.copyOf(reasons), ResumeEffects.restarted(choice, pullRequestState()));
        }
        requireArtifacts(reasons);
        requireMode(reasons, "plan");
        requireStepLimit(reasons);
        requirePhase(reasons, "build");
        ResumeBudget.Cost cost = budget.rebuilding(total);
        add(reasons, cost.refusal());
        return new Option(choice, "Go back to the plan decision", item.generation() + 1, consequences
                + " Reuse the approved specification and plan without redrafting. The old approval expires. Start step one only after fresh plan approval.",
                head, cost, List.copyOf(reasons), ResumeEffects.restarted(choice, pullRequestState()));
    }

    private String restartDescription() {
        String disposition = evidence.targets().pullRequest() == null ? "No pull request to close."
                : evidence.closure().confirmed() ? "The old pull request is closed. Keep its branch and all human commits."
                : "Close the old pull request. Preserve its branch and all human commits.";
        return "Advance one generation. Clear execution, steps and checkpoints. " + disposition
                + " Build from the configured base on a new branch and deliver a new pull request on success.";
    }

    private List<String> common() {
        List<String> reasons = new ArrayList<>(evidence.common());
        if (item.policy().selected() == null) add(reasons, item.policy().reason());
        add(reasons, item.progress().limitReached(item.policy().limits(), "intake"));
        return reasons;
    }

    private void requirePhase(List<String> reasons, String phase) {
        requireMode(reasons, phase);
        if (!evidence.capabilities().contains(phase)) reasons.add(phase + "_capability_unavailable");
    }

    private void requireMode(List<String> reasons, String phase) {
        WorkPolicy.Phase key = WorkPolicy.Phase.valueOf(phase.toUpperCase(Locale.ROOT));
        if ("off".equals(item.policy().effective().getOrDefault(key, "off"))) add(reasons, phase + "_off");
    }

    private void requireArtifacts(List<String> reasons) {
        WorkPreparation prepared = item.preparation();
        WorkDraft draft = item.draft();
        if (prepared == null) {
            reasons.add("preparation_missing");
            return;
        }
        if (draft != null && (!draft.specificationApproved() || !draft.planApproved()
                || !prepared.specification().equals(draft.specification()) || !prepared.plan().equals(draft.plan())))
            reasons.add("approved_draft_missing");
        if (evidence.artifacts().failure() != null) add(reasons, evidence.artifacts().failure());
        else if (total == 0 || total != evidence.artifacts().steps().size()) reasons.add("plan_steps_unconfirmed");
        if (prepared.bindingVersion() == WorkPreparation.STEPS_BINDING && item.steps() == null)
            reasons.add("step_cursor_missing");
    }

    private void requireStepLimit(List<String> reasons) {
        if (total > item.policy().limits().maxStepsPerPlan()) add(reasons, "maxStepsPerPlan");
    }

    private static void add(List<String> reasons, String reason) {
        if (reason != null && !reasons.contains(reason)) reasons.add(reason);
    }
}
