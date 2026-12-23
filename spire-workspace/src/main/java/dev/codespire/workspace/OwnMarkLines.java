package dev.codespire.workspace;

import org.eclipse.jgit.diff.RawText;
import org.eclipse.jgit.diff.Sequence;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.merge.MergeChunk;
import org.eclipse.jgit.merge.MergeResult;
import org.eclipse.jgit.merge.MergeStrategy;
import org.eclipse.jgit.merge.ResolveMerger;
import org.eclipse.jgit.revwalk.RevCommit;

import java.io.IOException;
import java.util.List;
import java.util.Map;

/**
 * The lines of a conflicted file that look like a mark but are its own text, such as a heading underlined with seven
 * equals signs. A line outside the conflicts counts once, however many sides hold it.
 *
 * <p>The merge is made again in memory rather than read from the build's history: the agent can rewrite the commit init
 * made, and then its half resolution would be the thing it is compared with.
 */
final class OwnMarkLines {

    private final Map<String, MergeResult<? extends Sequence>> conflicts;

    private final String baseTip;

    private OwnMarkLines(Map<String, MergeResult<? extends Sequence>> conflicts, String baseTip) {
        this.conflicts = conflicts;
        this.baseTip = baseTip;
    }

    /** Merges {@code base} into {@code approved} as {@link BaseMerge} did. */
    static OwnMarkLines of(Repository repo, RevCommit approved, RevCommit base) throws IOException {
        ResolveMerger merger = (ResolveMerger) MergeStrategy.RECURSIVE.newMerger(repo, true);
        merger.merge(approved, base);
        return new OwnMarkLines(merger.getMergeResults(), base.name());
    }

    /** Whether the merge left {@code path} in conflict. A file that merged cleanly never had a mark. */
    boolean conflicted(String path) {
        return conflicts.containsKey(path);
    }

    /** The mark-like lines both sides give the merged file, without the marks of the merge itself. */
    ConflictMarks in(String path) throws IOException {
        MergeResult<? extends Sequence> merged = conflicts.get(path);
        ConflictMarks.Counter counter = new ConflictMarks.Counter(baseTip);
        for (MergeChunk chunk : merged) {
            if (chunk.getConflictState() != MergeChunk.ConflictState.BASE_CONFLICTING_RANGE) {
                count(merged.getSequences(), chunk, counter);
            }
        }
        return counter.marks();
    }

    private static void count(List<? extends Sequence> sides, MergeChunk chunk, ConflictMarks.Counter counter)
            throws IOException {
        if (!(sides.get(chunk.getSequenceIndex()) instanceof RawText text)) {
            return;
        }
        for (int line = chunk.getBegin(); line < chunk.getEnd(); line++) {
            text.writeLine(counter, line);
            counter.write('\n');
        }
    }
}
