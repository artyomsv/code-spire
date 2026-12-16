package dev.codespire.worker.pipeline;

import dev.codespire.contract.scm.DiffLine;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.contract.scm.Hunk;
import dev.codespire.contract.scm.LineType;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;

/**
 * The lines of one file that changed between two versions of the same pull request (force-push design §2, step 3).
 * Each version's changes are the ordered list of its added and removed lines; the two lists are matched in order, so a
 * line that moved is a change. An unmatched line now marks its line (an added one) or the line at its place (a removed
 * one). An added line then that is gone with nothing in its place, or a removal then that is gone, is an undo, which
 * may break code nobody touched, so the file is whole ({@link DeltaLines#WHOLE_FILE}).
 */
final class InterdiffLines {

    /** Above this many changed lines on either side the match is not tried (it is quadratic): the file is whole. */
    static final int MAX_LINES = 2_000;

    /** One added or removed line: its text, and the new-side line that marks it. */
    private record Change(LineType type, String text, Integer mark) {
    }

    private InterdiffLines() {
    }

    /** The changed new-side lines of {@code now}: none, some, or {@link DeltaLines#WHOLE_FILE}. */
    static Set<Integer> of(FilePatch then, FilePatch now) {
        if (then == null || unreadable(now) || unreadable(then)) {
            return DeltaLines.WHOLE_FILE;
        }
        if (now.hunks().isEmpty() && Objects.equals(now.oldPath(), now.newPath())) {
            return DeltaLines.WHOLE_FILE; // a modified file whose patch the forge left out (DeltaLines.pullRequestLines)
        }
        List<Change> before = changes(then);
        List<Change> after = changes(now);
        if (before.size() > MAX_LINES || after.size() > MAX_LINES) {
            return DeltaLines.WHOLE_FILE;
        }
        return unmatched(before, after);
    }

    /** True when a hunk holds one of {@code changed}, which are lines of the hunk itself. */
    static boolean touches(Hunk hunk, Set<Integer> changed) {
        if (hunk.lines() == null) {
            return false;
        }
        for (DiffLine line : hunk.lines()) {
            if (line.type() != LineType.REMOVED && line.newLine() != null && changed.contains(line.newLine())) {
                return true;
            }
        }
        return false;
    }

    private static boolean unreadable(FilePatch patch) {
        return patch.binary() || patch.tooLarge() || patch.hunks() == null;
    }

    private static Set<Integer> unmatched(List<Change> before, List<Change> after) {
        int[][] common = common(before, after);
        Gap gap = new Gap();
        int i = 0;
        int j = 0;
        while (i < before.size() || j < after.size()) {
            if (i < before.size() && j < after.size() && same(before.get(i), after.get(j))
                    && common[i][j] == common[i + 1][j + 1] + 1) {
                i++;
                j++;
                if (!gap.closed()) {
                    return DeltaLines.WHOLE_FILE;
                }
            } else if (j >= after.size() || i < before.size() && common[i + 1][j] >= common[i][j + 1]) {
                if (!gap.dropped(before.get(i++))) {
                    return DeltaLines.WHOLE_FILE;
                }
            } else if (!gap.marked(after.get(j++))) {
                return DeltaLines.WHOLE_FILE;
            }
        }
        return gap.closed() ? gap.changed : DeltaLines.WHOLE_FILE;
    }

    /** The longest common subsequence lengths of every pair of suffixes. */
    private static int[][] common(List<Change> before, List<Change> after) {
        int[][] common = new int[before.size() + 1][after.size() + 1];
        for (int i = before.size() - 1; i >= 0; i--) {
            for (int j = after.size() - 1; j >= 0; j--) {
                common[i][j] = same(before.get(i), after.get(j)) ? common[i + 1][j + 1] + 1
                        : Math.max(common[i + 1][j], common[i][j + 1]);
            }
        }
        return common;
    }

    /**
     * The unmatched lines between two matched ones. An added line then that is gone is an edit when a line now was
     * added in its place, and an undo when none was; a removal then that is gone restores a line of the target branch.
     * Both undo cases make the file whole, as an ordinary push does when its compare changes a line outside the pull
     * request's own diff ({@code DeltaPatches}).
     */
    private static final class Gap {
        private final Set<Integer> changed = new TreeSet<>();
        private boolean addedThen;
        private boolean addedNow;

        /** False when the line then was a removal: the pull request no longer removes it. */
        boolean dropped(Change then) {
            addedThen = true;
            return then.type() == LineType.ADDED;
        }

        /** False when the line has no new-side mark (a hunk with no line on the new side). */
        boolean marked(Change now) {
            addedNow |= now.type() == LineType.ADDED;
            if (now.mark() == null) {
                return false;
            }
            changed.add(now.mark());
            return true;
        }

        /** Ends the gap; false when an added line then was dropped with nothing added in its place. */
        boolean closed() {
            boolean edit = !addedThen || addedNow;
            addedThen = false;
            addedNow = false;
            return edit;
        }
    }

    private static boolean same(Change a, Change b) {
        return a.type() == b.type() && a.text().equals(b.text());
    }

    /**
     * A patch's added and removed lines in order. A removed line is marked by the line that now stands at its place:
     * the next line of the hunk that is not removed, or the last such line before it at the end of the hunk, as
     * {@link DeltaLines#changedNewLines} marks a removal.
     */
    private static List<Change> changes(FilePatch patch) {
        List<Change> changes = new ArrayList<>();
        for (Hunk hunk : patch.hunks()) {
            List<DiffLine> lines = hunk.lines() == null ? List.of() : hunk.lines();
            Integer lastNew = null;
            List<Integer> pending = new ArrayList<>(); // removals waiting for the line at their place
            for (DiffLine line : lines) {
                if (line.type() == LineType.REMOVED) {
                    pending.add(changes.size());
                    changes.add(new Change(LineType.REMOVED, text(line), null));
                    continue;
                }
                for (int index : pending) {
                    changes.set(index, new Change(LineType.REMOVED, changes.get(index).text(), line.newLine()));
                }
                pending.clear();
                if (line.type() == LineType.ADDED) {
                    changes.add(new Change(LineType.ADDED, text(line), line.newLine()));
                }
                lastNew = line.newLine();
            }
            for (int index : pending) {
                changes.set(index, new Change(LineType.REMOVED, changes.get(index).text(), lastNew));
            }
        }
        return changes;
    }

    private static String text(DiffLine line) {
        return line.content() == null ? "" : line.content().stripTrailing();
    }
}
