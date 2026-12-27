package dev.codespire.workspace;

import org.eclipse.jgit.diff.DiffEntry;
import org.eclipse.jgit.diff.RenameDetector;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.eclipse.jgit.treewalk.filter.TreeFilter;

import java.io.IOException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Where a build moved the files that conflicted, so that a mark cannot leave the scan by a rename. */
final class MovedConflicts {

    /**
     * How alike two files must be, in percent. Below git's own 50: a file with its marks holds both sides, so it can be
     * twice as long as either side alone.
     */
    private static final int RENAME_SCORE = 35;

    private final Repository repo;

    private final Set<String> conflicts;

    MovedConflicts(Repository repo, Set<String> conflicts) {
        this.repo = repo;
        this.conflicts = conflicts;
    }

    /** The old path by the new one, for each conflicted file of {@code sides} that {@code built} holds elsewhere. */
    Map<String, String> in(RevCommit built, List<RevCommit> sides) throws IOException {
        Map<String, String> moved = new HashMap<>();
        for (RevCommit side : sides) {
            for (DiffEntry entry : renames(side, built)) {
                moved.putIfAbsent(entry.getNewPath(), entry.getOldPath());
            }
        }
        return moved;
    }

    private List<DiffEntry> renames(RevCommit side, RevCommit built) throws IOException {
        RenameDetector detector = new RenameDetector(repo);
        detector.setRenameScore(RENAME_SCORE);
        // No limit: only conflicted files are sources, and those are few.
        detector.setRenameLimit(0);
        detector.addAll(candidates(side, built));
        return detector.compute().stream()
                .filter(entry -> entry.getChangeType() == DiffEntry.ChangeType.RENAME)
                .toList();
    }

    private List<DiffEntry> candidates(RevCommit side, RevCommit built) throws IOException {
        try (TreeWalk tree = new TreeWalk(repo)) {
            tree.setRecursive(true);
            tree.setFilter(TreeFilter.ANY_DIFF);
            tree.addTree(side.getTree());
            tree.addTree(built.getTree());
            return DiffEntry.scan(tree).stream().filter(this::mayBeMoved).toList();
        }
    }

    private boolean mayBeMoved(DiffEntry entry) {
        return entry.getChangeType() == DiffEntry.ChangeType.ADD
                || entry.getChangeType() == DiffEntry.ChangeType.DELETE && conflicts.contains(entry.getOldPath());
    }
}
