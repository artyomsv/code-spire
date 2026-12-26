package dev.codespire.orchestrator.work;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ScmProvider;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.NotFoundException;
import java.util.Collections;
import java.util.Optional;
import java.util.Set;

/**
 * Whether the base branch moved in a way that matters to a pull request whose merge failed (artyomsv/code-spire#754). In a
 * busy repository the base moves during nearly every repair, so the move alone would pay for each failed merge twice. Two
 * forge requests; never called under the item lock.
 */
@ApplicationScoped
class WorkBaseMove {
    @Inject WorkLandReads reads;
    @Inject ProviderClients clients;
    @Inject WorkSourceRegistry sources;

    /**
     * Whether {@code merged..tip} changes a file that the pull request changes too. A list that the forge cannot give in
     * full counts as yes. A read that failed throws, and is no answer.
     *
     * @param merged the base commit that was merged already
     * @param tip the base commit of now
     */
    boolean touches(WorkItemEvent item, String merged, String tip) {
        ScmProvider account = reads.readingAccount(item.repositoryId()).orElseThrow(() -> new IllegalStateException(
                "Work item " + item.workItemId() + ": no enabled FACTORY or REVIEWER account can read what the base branch changed"));
        RepoRef repo = sources.get(item.sourceId()).orElseThrow(NotFoundException::new).repository();
        return touches(clients.diffSource(account), repo, new Move(merged, tip, item.progress().execution().head()));
    }

    /** The base from {@code merged} to {@code tip}, beside the pull request's {@code head}. */
    record Move(String merged, String tip, String head) {}

    static boolean touches(DiffSource source, RepoRef repo, Move move) {
        Optional<Set<String>> moved = source.fetchChangedPaths(repo, move.merged(), move.tip());
        if (moved.isEmpty()) return true;
        if (moved.orElseThrow().isEmpty()) return false;
        Optional<Set<String>> changed = source.fetchChangedPaths(repo, move.tip(), move.head());
        return changed.isEmpty() || !Collections.disjoint(moved.orElseThrow(), changed.orElseThrow());
    }
}
