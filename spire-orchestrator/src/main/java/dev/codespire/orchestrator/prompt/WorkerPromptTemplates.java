package dev.codespire.orchestrator.prompt;

import dev.codespire.contract.llm.LensAdditions;
import dev.codespire.contract.llm.PromptKind;
import dev.codespire.contract.llm.PromptTemplate;
import dev.codespire.contract.scm.RepoRef;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Resolves the operator override for a prompt kind to attach onto a command — the prompt analog of
 * {@link dev.codespire.orchestrator.llm.WorkerLlmCredentials}. Returns {@code null} when the kind is
 * not customized, so the worker falls back to the built-in default (no command bloat, common case).
 */
@ApplicationScoped
public class WorkerPromptTemplates {

    @Inject
    PromptRegistry registry;

    /**
     * The override to attach to a command, most specific first: the repository's, else the global
     * one, else null so the worker uses the built-in default (no command bloat in the common case).
     */
    public PromptTemplate forKind(PromptKind kind, RepoRef repo) {
        return registry.customized(kind, PromptScope.of(repo))
                .or(() -> registry.customized(kind, PromptScope.GLOBAL))
                .orElse(null);
    }

    /**
     * The repository's lens additions (review quality increment 2b), resolved per lens like {@link #forKind}: the
     * repository's row, else the global row, else nothing. A blank repository row is that repository's answer ("add
     * nothing") and hides the global one, as a repository row does for every other kind.
     */
    /**
     * The prompts a {@code GenerateReview} carries for this repository: each null when not customized, and the lens
     * additions null when there are none, so the common case adds nothing to the command.
     */
    public record CommandPrompts(PromptTemplate review, PromptTemplate reconcile, LensAdditions lensAdditions) {
    }

    public CommandPrompts forReviewCommand(RepoRef repo) {
        LensAdditions additions = lensAdditions(repo);
        return new CommandPrompts(forKind(PromptKind.REVIEW, repo), forKind(PromptKind.RECONCILE, repo),
                LensAdditions.NONE.equals(additions) ? null : additions);
    }

    public LensAdditions lensAdditions(RepoRef repo) {
        return LensAdditions.from(kind -> {
            PromptTemplate row = forKind(kind, repo);
            return row == null ? "" : row.system();
        });
    }
}
