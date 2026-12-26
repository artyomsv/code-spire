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
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * Whether the base branch moved in a way that matters to a pull request whose merge failed (artyomsv/code-spire#754). In a
 * busy repository the base moves during nearly every repair, so the move alone would pay for each failed merge twice. Three
 * forge requests at most; never called under the item lock.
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
        Optional<Map<String, String>> now = source.fetchChangedFiles(repo, move.merged(), move.tip());
        if (now.isEmpty()) return true;
        // A base that was reset also dropped commits, and only the other direction shows them.
        Optional<Map<String, String>> before = source.fetchChangedFiles(repo, move.tip(), move.merged());
        if (before.isEmpty()) return true;
        Set<String> moved = differing(before.orElseThrow(), now.orElseThrow());
        if (moved.isEmpty()) return false;
        Optional<Map<String, String>> changed = source.fetchChangedFiles(repo, move.tip(), move.head());
        return changed.isEmpty() || !Collections.disjoint(moved, changed.orElseThrow().keySet());
    }

    /** The paths that differ between two commits, from what each changed since the commit they share. */
    private static Set<String> differing(Map<String, String> one, Map<String, String> other) {
        Set<String> paths = new HashSet<>(one.keySet());
        paths.addAll(other.keySet());
        // The same content on both sides, for example of a commit that was picked onto the new base, is no move.
        paths.removeIf(path -> Objects.equals(one.get(path), other.get(path)));
        return paths;
    }
}
