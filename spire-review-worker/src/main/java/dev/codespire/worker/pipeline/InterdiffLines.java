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
 * one). An added line then that is gone is an edit only when a line now was added at its place; with none there, or a
 * removal then that is gone, it is an undo, which may break code nobody touched, so the file is whole
 * ({@link DeltaLines#WHOLE_FILE}).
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
        return hunk.lines().stream().anyMatch(line -> line.type() != LineType.REMOVED && line.newLine() != null
                && changed.contains(line.newLine()));
    }

    private static boolean unreadable(FilePatch patch) {
        return patch.binary() || patch.tooLarge() || patch.hunks() == null;
    }

    /**
     * Walks the two lists along their longest common subsequence. The unmatched lines between two matched ones form a
     * gap; each gap is judged when the next match (or the end) closes it, with the line offsets of the matches on
     * either side of it: a rebase may have moved lines between an earlier match and the gap.
     */
    private static Set<Integer> unmatched(List<Change> before, List<Change> after) {
        int[][] common = common(before, after);
        Gap gap = new Gap();
        Integer offset = null;
        int i = 0;
        int j = 0;
        boolean ok = true;
        while (ok && (i < before.size() || j < after.size())) {
            if (i < before.size() && j < after.size() && matches(common, before, after, i, j)) {
                Integer here = offsetOf(before.get(i++), after.get(j++));
                ok = gap.closed(offsets(offset, here));
                offset = here != null ? here : offset;
            } else if (j >= after.size() || i < before.size() && common[i + 1][j] >= common[i][j + 1]) {
                ok = gap.dropped(before.get(i++));
            } else {
                ok = gap.marked(after.get(j++));
            }
        }
        return ok && gap.closed(offsets(offset, null)) ? gap.changed : DeltaLines.WHOLE_FILE;
    }

    /** The offsets of the matches before and after a gap that have one; zero when neither has. */
    private static List<Integer> offsets(Integer before, Integer after) {
        List<Integer> offsets = new ArrayList<>();
        if (before != null) {
            offsets.add(before);
        }
        if (after != null) {
            offsets.add(after);
        }
        return offsets.isEmpty() ? List.of(0) : offsets;
    }

    /** True when the lines at {@code i} and {@code j} are the same and the longest match goes through both. */
    private static boolean matches(int[][] common, List<Change> before, List<Change> after, int i, int j) {
        return same(before.get(i), after.get(j)) && common[i][j] == common[i + 1][j + 1] + 1;
    }

    /** How far a matched line moved: its line now less its line then; null when either has no mark. */
    private static Integer offsetOf(Change then, Change now) {
        return then.mark() == null || now.mark() == null ? null : now.mark() - then.mark();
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
            addChanges(hunk, changes);
        }
        return changes;
    }

    private static void addChanges(Hunk hunk, List<Change> changes) {
        Integer lastNew = null;
        List<String> pending = new ArrayList<>(); // removals waiting for the line at their place
        for (DiffLine line : hunk.lines() == null ? List.<DiffLine>of() : hunk.lines()) {
            if (line.type() == LineType.REMOVED) {
                pending.add(text(line));
                continue;
            }
            flush(pending, line.newLine(), changes);
            if (line.type() == LineType.ADDED) {
                changes.add(new Change(LineType.ADDED, text(line), line.newLine()));
            }
            lastNew = line.newLine();
        }
        flush(pending, lastNew, changes);
    }

    /** Adds the waiting removals, each marked by {@code mark}, before the line that stands at their place. */
    private static void flush(List<String> pending, Integer mark, List<Change> changes) {
        pending.forEach(removed -> changes.add(new Change(LineType.REMOVED, removed, mark)));
        pending.clear();
    }

    private static String text(DiffLine line) {
        return line.content() == null ? "" : line.content().stripTrailing();
    }

    /**
     * The unmatched lines between two matched ones. An added line then that is gone is an edit only when a line now
     * was added at its place: at its line then moved by the offset of the match before or after the gap, give or take
     * the number of lines gone in the gap (review of PR artyomsv/code-spire#580: a line added far away must not hide an undo). Otherwise,
     * and for a removal then that is gone (a restored line of the target branch), it is an undo, as an ordinary push's
     * compare that changes a line outside the pull request's own diff is ({@code DeltaPatches}).
     */
    private static final class Gap {
        private final Set<Integer> changed = new TreeSet<>();
        private final List<Integer> gone = new ArrayList<>();
        private final List<Integer> added = new ArrayList<>();

        /** False when the line then was a removal: the pull request no longer removes it. */
        boolean dropped(Change then) {
            gone.add(then.mark());
            return then.type() == LineType.ADDED && then.mark() != null;
        }

        /** False when the line has no new-side mark (a hunk with no line on the new side). */
        boolean marked(Change now) {
            if (now.mark() == null) {
                return false;
            }
            if (now.type() == LineType.ADDED) {
                added.add(now.mark());
            }
            changed.add(now.mark());
            return true;
        }

        /** Ends the gap; false when a line then is gone with no line now added at its place. */
        boolean closed(List<Integer> offsets) {
            int slack = gone.size();
            boolean edit = offsets.stream().anyMatch(offset -> gone.stream().allMatch(line -> added.stream()
                    .anyMatch(mark -> Math.abs(mark - (line + offset)) <= slack)));
            gone.clear();
            added.clear();
            return edit;
        }
    }
}
