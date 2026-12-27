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

    private final Map<String, String> moved;

    private final String baseTip;

    private OwnMarkLines(Map<String, MergeResult<? extends Sequence>> conflicts, Map<String, String> moved, String baseTip) {
        this.conflicts = conflicts;
        this.moved = moved;
        this.baseTip = baseTip;
    }

    /** Merges the base into the approved head as {@link BaseMerge} did, and finds where the build moved its conflicts. */
    static OwnMarkLines of(Repository repo, ConflictMarkScan.Repair repair) throws IOException {
        ResolveMerger merger = (ResolveMerger) MergeStrategy.RECURSIVE.newMerger(repo, true);
        merger.merge(repair.approved(), repair.base());
        Map<String, MergeResult<? extends Sequence>> conflicts = merger.getMergeResults();
        Map<String, String> moved = new MovedConflicts(repo, conflicts.keySet())
                .in(repair.built(), List.of(repair.approved(), repair.base()));
        return new OwnMarkLines(conflicts, moved, repair.base().name());
    }

    /** Whether the file the build has at {@code path} was in conflict. One that merged cleanly never had a mark. */
    boolean conflicted(String path) {
        return conflicts.containsKey(source(path));
    }

    private String source(String path) {
        return conflicts.containsKey(path) ? path : moved.get(path);
    }

    /** The mark-like lines both sides give the merged file, without the marks of the merge itself. */
    ConflictMarks in(String path) throws IOException {
        MergeResult<? extends Sequence> merged = conflicts.get(source(path));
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
