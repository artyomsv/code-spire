package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkPreparation;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/** Never infer publication from a branch name. A build claim records one before it is pushed. */
@ApplicationScoped
public class ResumeTargets {
    @Inject WorkPreparationSweep branches;
    @Inject WorkLandReads pulls;
    @Inject WorkRestartClosure factory;

    public record Branch(String name, String head) {}
    public record Targets(Branch configuredBase, Branch preparedBase, String preparedCommit,
                          Branch workBranch, PullRequestRef pullRequest, String recordedHead,
                          String pullRequestHead, String pullRequestState, String refusal) {}

    Targets read(WorkItemEvent item, String configured, WorkSourceRegistry.Source source) {
        Branch base = branch(item, configured);
        WorkPreparation preparation = item.preparation();
        String prepared = preparation == null ? null : preparation.baseBranch();
        Branch original = prepared != null && prepared.equals(configured) ? base : branch(item, prepared);
        WorkExecution execution = item.progress().execution();
        PullRequestRef pull = execution == null ? null : execution.pullRequest();
        String name = item.control() == null ? null : item.control().branch();
        Branch work = pull == null ? new Branch(name, null) : branch(item, name);
        LandState state = pull == null ? null : pullRequest(item, pull);
        // Without a land reader, verify the numbered request through the factory adapter.
        if (pull != null && state == null && !"land".equals(item.phase()) && work.head() != null) {
            try {
                var target = new dev.codespire.contract.port.PullRequestCloser.Target(source.repository(), pull.number(),
                        pull.url(), item.control().factoryActor(), name, prepared, work.head());
                var observed = factory.client(item).inspect(target);
                String failure = switch (observed) {
                    case OPEN -> null;
                    case CLOSED -> "pull_request_not_open";
                    case MERGED -> "readmission_landed";
                };
                return new Targets(base, original, preparation.baseCommit(), work, pull, execution.head(),
                        work.head(), observed.name().toLowerCase(java.util.Locale.ROOT), failure);
            } catch (RuntimeException unavailable) {
                // Retain the refusal below if the exact identity cannot be verified.
            }
        }
        return new Targets(base, original, preparation == null ? null : preparation.baseCommit(), work, pull,
                pull == null ? null : execution.head(), state == null ? null : state.headSha(),
                state == null ? null : state.state(), pull == null ? null : refusal(work, state, prepared));
    }

    static String refusal(Branch work, LandState state, String prepared) {
        if (state == null) return "pull_request_unavailable";
        if (state.merged()) return "readmission_landed";
        if (!"open".equals(state.state())) return "pull_request_not_open";
        if (work.head() == null) return "work_branch_unavailable";
        if (!work.name().equals(state.headBranch()) || prepared == null || !prepared.equals(state.baseBranch()))
            return "pull_request_branch_changed";
        if (!work.head().equals(state.headSha())) return "pull_request_head_changed_during_read";
        return null;
    }

    private LandState pullRequest(WorkItemEvent item, PullRequestRef pull) {
        try {
            return pulls.readPullRequest(item, pull.number());
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private Branch branch(WorkItemEvent item, String name) {
        if (name == null || name.isBlank()) return new Branch(name, null);
        try {
            String head = branches.head(item, name);
            if (head != null && head.matches("[0-9a-f]{40}")) return new Branch(name, head);
        } catch (RuntimeException unavailable) {
            // A missing head refuses only the choices which need that branch.
        }
        return new Branch(name, null);
    }
}
