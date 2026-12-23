package dev.codespire.workspace;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.MergeCommand;
import org.eclipse.jgit.api.MergeResult;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Set;
import java.util.TreeSet;

/**
 * Merges a pull request's base into the workspace before the agent starts (artyomsv/code-spire#694).
 *
 * <p>The agent may not change a protected file, and a base merge changes every file the base changed. An agent asked to
 * merge therefore kept the old protected files, or did not merge at all, and the push gate refused both. The trusted init
 * makes the merge instead, so the base's own files arrive untouched and the agent only resolves what conflicts.
 *
 * <p>A conflict is committed too, with its marks: the merge commit then always has the base's commit as a parent, and an
 * agent that aborts a merge or saves its work cannot lose it. {@link PublishRepo#conflictMarksLeft} finds marks nobody
 * resolved, so no build whose last commit still holds one is published. The commit with the marks stays in the branch's
 * history, below the one that resolves it.
 *
 * <p>A conflict without marks, such as a file one side deleted, keeps the side that is still there. The agent is told of
 * it; for a protected file, which it may not change, the push gate refuses the pull request's side over the base's.
 */
public final class BaseMerge {

    /** In the workspace's git directory: the files that conflicted, one per line, each a JSON string; empty when none did. */
    public static final String CONFLICTS_FILE = "spire-conflicts";

    private static final String LABEL_PREFIX = "spire-base-";

    private BaseMerge() {
    }

    /**
     * Merges {@code baseTip} into the checked-out branch and commits the merge.
     *
     * @throws IllegalArgumentException when the clone does not hold {@code baseTip}
     * @throws IllegalStateException    when the merge could not be made or recorded
     */
    public static void into(Path workspace, String baseTip) throws IOException, GitAPIException {
        try (Git git = Git.open(workspace.toFile())) {
            Repository repository = git.getRepository();
            ObjectId tip = repository.resolve(baseTip);
            if (tip == null || !repository.getObjectDatabase().has(tip)) {
                throw new IllegalArgumentException("the base commit to merge, " + baseTip + ", is not in the clone");
            }
            MergeResult.MergeStatus status = git.merge().include(label(baseTip), tip)
                    .setFastForward(MergeCommand.FastForwardMode.NO_FF).setCommit(false).call().getMergeStatus();
            Set<String> conflicts = switch (status) {
                case ALREADY_UP_TO_DATE, MERGED_NOT_COMMITTED -> Set.of();
                case CONFLICTING -> staged(git);
                default -> throw new IllegalStateException("the base commit " + baseTip + " could not be merged: " + status);
            };
            if (status != MergeResult.MergeStatus.ALREADY_UP_TO_DATE) {
                git.commit().setMessage("Merge base commit " + baseTip).setNoVerify(true).call();
            }
            writeList(repository, baseTip, conflicts);
        }
    }

    /** The name the base's side carries in a conflict mark: no text a repository holds by itself looks like it. */
    static String label(String baseTip) {
        return LABEL_PREFIX + baseTip;
    }

    /** Stages every conflicted path as the merge left it: with marks, or the side that is still there. */
    private static Set<String> staged(Git git) throws IOException, GitAPIException {
        Path root = git.getRepository().getWorkTree().toPath();
        Set<String> conflicts = unmerged(git.getRepository().readDirCache());
        for (String path : conflicts) {
            if (Files.exists(root.resolve(path), LinkOption.NOFOLLOW_LINKS)) {
                git.add().addFilepattern(path).call();
            } else {
                git.rm().setCached(true).addFilepattern(path).call();
            }
        }
        Set<String> left = unmerged(git.getRepository().readDirCache());
        if (!left.isEmpty()) {
            throw new IllegalStateException("a conflict could not be recorded for the agent: " + left);
        }
        return conflicts;
    }

    private static Set<String> unmerged(DirCache index) {
        Set<String> paths = new TreeSet<>();
        for (int i = 0; i < index.getEntryCount(); i++) {
            DirCacheEntry entry = index.getEntry(i);
            if (entry.getStage() != DirCacheEntry.STAGE_0) {
                paths.add(entry.getPathString());
            }
        }
        return paths;
    }

    private static void writeList(Repository repository, String baseTip, Set<String> conflicts) throws IOException {
        Path root = repository.getWorkTree().toPath();
        StringBuilder list = new StringBuilder();
        for (String path : conflicts) {
            list.append(isMarked(root.resolve(path), baseTip) ? "marks: " : "no marks: ")
                    .append(quoted(path)).append('\n');
        }
        Files.writeString(repository.getDirectory().toPath().resolve(CONFLICTS_FILE), list);
    }

    /** The path as a JSON string: one line whatever the name holds, and no two names written alike. */
    static String quoted(String path) {
        StringBuilder text = new StringBuilder("\"");
        for (char c : path.toCharArray()) {
            if (c == '"' || c == '\\') {
                text.append('\\').append(c);
            } else if (Character.isISOControl(c)) {
                text.append(String.format("\\u%04x", (int) c));
            } else {
                text.append(c);
            }
        }
        return text.append('"').toString();
    }

    private static boolean isMarked(Path file, String baseTip) throws IOException {
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            return false;
        }
        try (InputStream content = Files.newInputStream(file)) {
            return ConflictMarks.in(content, baseTip).ends() > 0;
        }
    }
}
