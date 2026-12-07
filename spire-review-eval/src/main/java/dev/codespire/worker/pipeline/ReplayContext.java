package dev.codespire.worker.pipeline;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.review.ContextContribution;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.ContextRequest;
import dev.codespire.contract.review.ReviewAgents;
import dev.codespire.contract.review.RuleFile;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.llm.AgentCap;
import dev.codespire.worker.adapters.RulesContextProvider;

import java.util.List;
import java.util.Objects;
import java.util.stream.Stream;

/**
 * A replayed head's context, as the product assembles it for an API review: the rule and agent files of the target
 * branch chosen by {@link RepoRuleFiles} for the changed paths ({@code DiffWorker}), turned into context items by
 * {@link RulesContextProvider}, with the repository agents capped at the default of Max repository agents per review
 * ({@code AssembledContextReader.load}). Linked tickets, documents, code context and CI state are not gathered, as the
 * harness replay gathers none either.
 */
public final class ReplayContext {

    private ReplayContext() {
    }

    public static List<ContextItem> of(DiffSource source, PullRequest pr, Diff diff) {
        List<RuleFile> rules = RepoRuleFiles.read(source, pr.repo(), pr.targetBranch(), changedPaths(diff),
                diff.truncated());
        ContextRequest request = new ContextRequest(ApiReplayPipeline.REVIEW_ID, pr.repo(), pr.prId(),
                pr.headCommit(), null, null, source.type(), null, null).withRuleFiles(rules);
        ContextContribution contribution = new RulesContextProvider().contribute(request).toCompletableFuture().join();
        return AgentCap.apply(contribution.items(), ReviewAgents.DEFAULT_MAX_REPO_AGENTS);
    }

    /** {@code DiffWorker.changedPaths}: both sides of a rename or a deletion. */
    private static List<String> changedPaths(Diff diff) {
        return diff.files().stream().flatMap(ReplayContext::paths).filter(Objects::nonNull).distinct().toList();
    }

    private static Stream<String> paths(FilePatch patch) {
        return Stream.of(patch.newPath(), patch.oldPath());
    }
}
