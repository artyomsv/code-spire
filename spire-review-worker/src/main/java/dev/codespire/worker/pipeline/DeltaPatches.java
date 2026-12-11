package dev.codespire.worker.pipeline;

import dev.codespire.contract.scm.DiffLine;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.contract.scm.Hunk;
import dev.codespire.contract.scm.LineType;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/**
 * The patches a round sends the model (round-aware re-review, slice 2): the pull request's own hunks that changed since
 * the prior head, never the compare's. The compare cannot tell a change merged in from the target branch from the
 * author undoing an earlier change of the pull request (review of PR #535): both are changes outside the pull
 * request's own diff, and an undo can break a caller nobody touched. So a compare that changes anything outside the
 * pull request's own diff sends nothing, and that round reads the whole change.
 */
final class DeltaPatches {

    private final List<FilePatch> compare;
    private final Map<String, Set<Integer>> compareLines;

    /**
     * @param compare      the compare's patches since the prior head; empty when the forge did not confirm the ancestry
     * @param compareLines their changed new-side lines ({@link DeltaLines#changedNewLines})
     */
    DeltaPatches(List<FilePatch> compare, Map<String, Set<Integer>> compareLines) {
        this.compare = compare;
        this.compareLines = compareLines;
    }

    /** The pull request's patches to send; none when the compare changed anything outside its own diff. */
    List<FilePatch> select(List<FilePatch> pullRequest) {
        Map<String, Set<Integer>> own = DeltaLines.pullRequestLines(pullRequest);
        if (compare.isEmpty() || compare.stream().anyMatch(c -> !inPullRequest(c, pullRequest, own))) {
            return List.of();
        }
        Map<String, Set<Integer>> lines = DeltaLines.intersect(compareLines, own);
        List<FilePatch> sent = new ArrayList<>();
        for (FilePatch patch : pullRequest) {
            selected(patch, lines).ifPresent(sent::add);
        }
        return sent;
    }

    /**
     * True when every change the compare made to this file is part of the pull request's own diff. A deletion or a
     * rename is only when the pull request diff makes the same file operation (review of PR #535: a rename of a file the
     * pull request added earlier shows there as an added file, and must not drop out of the delta unseen).
     */
    private boolean inPullRequest(FilePatch change, List<FilePatch> pullRequest, Map<String, Set<Integer>> own) {
        boolean fileOperation = change.newPath() == null
                || change.oldPath() != null && !change.oldPath().equals(change.newPath());
        if (fileOperation && pullRequest.stream().noneMatch(p -> Objects.equals(p.oldPath(), change.oldPath())
                && Objects.equals(p.newPath(), change.newPath()))) {
            return false;
        }
        if (change.newPath() == null) {
            return true;
        }
        Set<Integer> ownLines = own.get(change.newPath());
        Set<Integer> changed = compareLines.getOrDefault(change.newPath(), Set.of());
        if (ownLines == null) {
            return false;
        }
        return ownLines == DeltaLines.WHOLE_FILE || changed == DeltaLines.WHOLE_FILE || ownLines.containsAll(changed);
    }

    /**
     * One pull request patch as sent: a file it deleted since the prior head whole, a file it renamed since then with
     * its hunks that changed (none for a pure rename), and any other file with its hunks that hold a delta line.
     */
    private Optional<FilePatch> selected(FilePatch patch, Map<String, Set<Integer>> lines) {
        if (patch.newPath() == null) {
            return sameInCompare(patch) ? Optional.of(patch) : Optional.empty();
        }
        Set<Integer> changed = lines.getOrDefault(patch.newPath(), Set.of());
        boolean renamed = !Objects.equals(patch.oldPath(), patch.newPath()) && sameInCompare(patch);
        if (changed == DeltaLines.WHOLE_FILE || (patch.hunks() == null && !changed.isEmpty())) {
            return Optional.of(patch);
        }
        List<Hunk> hunks = patch.hunks() == null ? List.of()
                : patch.hunks().stream().filter(h -> touches(h, changed)).toList();
        if (hunks.isEmpty() && !renamed) {
            return Optional.empty();
        }
        return Optional.of(new FilePatch(patch.oldPath(), patch.newPath(), patch.change(), patch.language(),
                patch.binary(), patch.tooLarge(), hunks));
    }

    /** True when the compare made the same file operation: the same old and new path (a deletion or a rename). */
    private boolean sameInCompare(FilePatch patch) {
        return compare.stream().anyMatch(c -> Objects.equals(c.oldPath(), patch.oldPath())
                && Objects.equals(c.newPath(), patch.newPath()));
    }

    /**
     * True when a pull request hunk holds a delta line. Its changed lines, removal markers included, are lines of the
     * hunk itself, and pull request hunks never overlap, so any new-side line of it in {@code changed} is one.
     */
    private static boolean touches(Hunk hunk, Set<Integer> changed) {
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
}
