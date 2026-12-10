package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.scm.DiffLine;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.contract.scm.Hunk;
import dev.codespire.contract.scm.LineType;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

/** The new-side lines a diff changed, and whether a finding sits on one of them (the re-review delta). */
final class DeltaLines {

    /** A file whose changed lines are unknown (binary or too large): every line of it is in scope. */
    static final Set<Integer> WHOLE_FILE = Set.of(-1);

    /** True when any line of the finding's range is a changed line of its file. */
    static boolean inScope(Finding finding, Map<String, Set<Integer>> changed) {
        Set<Integer> lines = changed.get(finding.path());
        if (lines == null) {
            return false;
        }
        if (lines == WHOLE_FILE) {
            return true;
        }
        int start = finding.range().startLine();
        int end = Math.max(start, finding.range().endLine());
        // Walk the changed lines, never the range: a model-supplied range is not capped and may end at MAX_VALUE.
        for (int line : lines) {
            if (line >= start && line <= end) {
                return true;
            }
        }
        return false;
    }

    /**
     * The new-side lines each file changed: its added lines, and where lines were only removed, the line that now
     * stands at that place (the next line, or the last one at the end of a hunk). Context lines are not changes.
     */
    static Map<String, Set<Integer>> changedNewLines(List<FilePatch> patches) {
        Map<String, Set<Integer>> changed = new HashMap<>();
        for (FilePatch patch : patches) {
            if (patch.newPath() == null) {
                continue; // a deleted file: no finding can sit on it
            }
            if (patch.binary() || patch.tooLarge() || patch.hunks() == null) {
                changed.put(patch.newPath(), WHOLE_FILE);
                continue;
            }
            Set<Integer> lines = new TreeSet<>();
            for (Hunk hunk : patch.hunks()) {
                addHunk(hunk, lines);
            }
            changed.put(patch.newPath(), lines);
        }
        return changed;
    }

    private static void addHunk(Hunk hunk, Set<Integer> lines) {
        boolean afterRemoval = false;
        Integer lastNew = null;
        for (DiffLine line : hunk.lines()) {
            if (line.type() == LineType.REMOVED) {
                afterRemoval = true;
                continue;
            }
            if (line.type() == LineType.ADDED || afterRemoval) {
                lines.add(line.newLine());
            }
            afterRemoval = false;
            lastNew = line.newLine();
        }
        if (afterRemoval && lastNew != null) {
            lines.add(lastNew); // removed at the end of the hunk: the line before the removal marks the place
        }
    }

    /**
     * The pull request's own changed lines, for {@link #intersect}: as {@link #changedNewLines}, except that a modified
     * file whose patch has no hunks under its own path is a patch the forge left out, so every line of it may have
     * changed ({@link #WHOLE_FILE}). A pure rename, which also has no hunks, changed no line and stays empty.
     */
    static Map<String, Set<Integer>> pullRequestLines(List<FilePatch> patches) {
        Map<String, Set<Integer>> lines = changedNewLines(patches);
        for (FilePatch patch : patches) {
            boolean samePath = patch.newPath() != null && patch.newPath().equals(patch.oldPath());
            if (samePath && patch.hunks() != null && patch.hunks().isEmpty()) {
                lines.put(patch.newPath(), WHOLE_FILE);
            }
        }
        return lines;
    }

    /**
     * The compare's changed lines that are also lines of the pull request's own diff (spec §2): a file or a line that
     * came in only by merging the target branch is not part of the delta. {@link #WHOLE_FILE} on one side yields the
     * other side's lines; on both, {@link #WHOLE_FILE}. A file the pull request does not change is dropped.
     */
    static Map<String, Set<Integer>> intersect(Map<String, Set<Integer>> compare, Map<String, Set<Integer>> pullRequest) {
        Map<String, Set<Integer>> delta = new HashMap<>();
        compare.forEach((path, lines) -> {
            Set<Integer> own = pullRequest.get(path);
            if (own == null) {
                return;
            }
            if (own == WHOLE_FILE) {
                delta.put(path, lines);
            } else if (lines == WHOLE_FILE) {
                delta.put(path, own);
            } else {
                Set<Integer> both = new TreeSet<>(lines);
                both.retainAll(own);
                delta.put(path, both);
            }
        });
        return delta;
    }

    /**
     * True when every hunk holds as many lines as its header counts on each side. The parser keeps a hunk that ends
     * early (a response cut mid-hunk), so a missing line would read as unchanged; such a diff cannot bound a review.
     */
    static boolean complete(List<FilePatch> patches) {
        for (FilePatch patch : patches) {
            if (patch.hunks() == null) {
                continue;
            }
            for (Hunk hunk : patch.hunks()) {
                if (!complete(hunk)) {
                    return false;
                }
            }
        }
        return true;
    }

    private static boolean complete(Hunk hunk) {
        if (hunk.lines() == null) {
            return false;
        }
        long oldSide = 0;
        long newSide = 0;
        for (DiffLine line : hunk.lines()) {
            if (line.type() != LineType.ADDED) {
                oldSide++;
            }
            if (line.type() != LineType.REMOVED) {
                newSide++;
            }
        }
        return oldSide == hunk.oldLines() && newSide == hunk.newLines();
    }

    private DeltaLines() {
    }
}
