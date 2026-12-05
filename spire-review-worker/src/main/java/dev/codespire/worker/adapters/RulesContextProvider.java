package dev.codespire.worker.adapters;

import dev.codespire.contract.port.ContextProvider;
import dev.codespire.contract.port.FirstLevelOnly;
import dev.codespire.contract.review.ContextContribution;
import dev.codespire.contract.review.ContextItem;
import dev.codespire.contract.review.ContextRequest;
import dev.codespire.contract.review.ContribStatus;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Contributes a repository's own review rules — {@code .codespire} and its {@code .codespire.d/} files — as context
 * (EVENT-MODEL S4, {@code ContextContributed{source=RULES}}).
 *
 * <p>The reviewer otherwise sees only the diff and the ticket: what a change does and what it was
 * meant to do, but never how this team writes code. One bot account reviews every repository in a
 * workspace, so a single global prompt has to be vague enough to cover a Java service and a React app
 * at once. Rules that live in the repository are the mechanism that scales with that.
 *
 * <p><b>Credential-free by construction.</b> Every other provider fetches from a third-party system
 * with a credential from the context registry; this one would need the SCM credential, which the
 * aggregator is deliberately never given (ADR-015 brokers least privilege, and the context path
 * cannot be trusted with a token that can also write comments). So the file is read at diff-fetch,
 * where an SCM client already exists, and arrives here as text. Same split as
 * {@code ContextReferenceSource}: the credentialed step happens where credentials already are.
 *
 * <p>The content is untrusted and stays untrusted — the prompt builder fences it like every other
 * context item. That fence does not make the rules safe to take from the PR head, which is why they
 * are read from the target branch; see {@code DiffSource.fetchTextFileOnBranch}.
 */
// FirstLevelOnly: the rules ride on the command, never on a discovered reference. Run again at level 2
// they were added twice, and an item with no uri escapes the dedup (factory PR #42, 2026-10-08).
public class RulesContextProvider implements ContextProvider, FirstLevelOnly {

    public static final String SOURCE = "RULES";

    @Override
    public String source() {
        return SOURCE;
    }

    @Override
    public boolean supports(ContextRequest request) {
        return !request.rules().isEmpty();
    }

    /**
     * One item per rule file, in the order the diff worker chose (the budget order): a delivered file as
     * {@link ContextItem#RULE} with its name as the title, a file that was not delivered as
     * {@link ContextItem#RULE_NOT_DELIVERED} with the reason as the body. No clip here: the review budgets the rules
     * itself and cuts at file boundaries (review quality increment 4a).
     */
    @Override
    public CompletionStage<ContextContribution> contribute(ContextRequest request) {
        if (!supports(request)) {
            // EMPTY, not ERROR: most repositories have no rules file, and that is not a miss.
            return CompletableFuture.completedFuture(
                    new ContextContribution(SOURCE, ContribStatus.EMPTY, List.of(), 0));
        }
        List<ContextItem> items = request.rules().stream()
                .map(file -> file.delivered()
                        ? new ContextItem(file.agent() ? ContextItem.AGENT : ContextItem.RULE, file.name(),
                                file.text().strip(), null)
                        : new ContextItem(ContextItem.RULE_NOT_DELIVERED, file.name(), file.note(), null))
                .toList();
        return CompletableFuture.completedFuture(new ContextContribution(SOURCE, ContribStatus.OK, items, 0));
    }
}
