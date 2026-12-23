package dev.codespire.workspace;

import org.eclipse.jgit.lib.FileMode;
import org.eclipse.jgit.lib.ObjectStream;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.revwalk.RevCommit;
import org.eclipse.jgit.treewalk.TreeWalk;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Finds the files of a build that still hold a conflict mark of init's base merge ({@link BaseMerge}).
 *
 * <p>The end mark names the base's commit, so one of those is always left over. An opening or a separator line can be the
 * repository's own text, an example or a heading, so it counts only in a file that conflicted, and only where the file
 * holds more of them than its own text does ({@link OwnMarkLines}). Only files that differ from both sides are read: a
 * side's own file holds no mark of this merge.
 */
final class ConflictMarkScan {

    private static final int APPROVED = 0;
    private static final int BASE = 1;
    private static final int BUILT = 2;

    private final Repository repo;

    private final String baseTip;

    /** Made only when a file needs it, which is rare. */
    private OwnMarkLines own;

    ConflictMarkScan(Repository repo, String baseTip) {
        this.repo = repo;
        this.baseTip = baseTip;
    }

    /** The paths of {@code built} with marks left, where the merge was of {@code base} into {@code approved}. */
    List<String> left(RevCommit approved, RevCommit base, RevCommit built) throws IOException {
        try (TreeWalk tree = new TreeWalk(repo)) {
            tree.setRecursive(true);
            tree.addTree(approved.getTree());
            tree.addTree(base.getTree());
            tree.addTree(built.getTree());
            return left(tree, approved, base);
        }
    }

    private List<String> left(TreeWalk tree, RevCommit approved, RevCommit base) throws IOException {
        List<String> left = new ArrayList<>();
        while (tree.next()) {
            if (differsFromBothSides(tree) && holdsMarks(tree, approved, base)) {
                left.add(tree.getPathString());
            }
        }
        return left;
    }

    private static boolean differsFromBothSides(TreeWalk tree) {
        return isFile(tree, BUILT) && !tree.idEqual(BUILT, APPROVED) && !tree.idEqual(BUILT, BASE);
    }

    private boolean holdsMarks(TreeWalk tree, RevCommit approved, RevCommit base) throws IOException {
        ConflictMarks built = built(tree);
        if (!built.any() || built.ends() > 0) {
            return built.ends() > 0;
        }
        if (own == null) {
            own = OwnMarkLines.of(repo, approved, base);
        }
        String path = tree.getPathString();
        return own.conflicted(path) && built.exceeds(own.in(path));
    }

    private ConflictMarks built(TreeWalk tree) throws IOException {
        try (ObjectStream content = repo.open(tree.getObjectId(BUILT)).openStream()) {
            return ConflictMarks.in(content, baseTip);
        }
    }

    private static boolean isFile(TreeWalk tree, int side) {
        FileMode mode = tree.getFileMode(side);
        return FileMode.REGULAR_FILE.equals(mode) || FileMode.EXECUTABLE_FILE.equals(mode);
    }
}
