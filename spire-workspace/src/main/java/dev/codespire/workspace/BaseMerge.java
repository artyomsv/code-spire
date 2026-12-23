package dev.codespire.workspace;

import org.eclipse.jgit.api.Git;
import org.eclipse.jgit.api.MergeCommand;
import org.eclipse.jgit.api.MergeResult;
import org.eclipse.jgit.api.errors.GitAPIException;
import org.eclipse.jgit.dircache.DirCache;
import org.eclipse.jgit.dircache.DirCacheEntry;
import org.eclipse.jgit.lib.ObjectId;
import org.eclipse.jgit.lib.Repository;
import org.eclipse.jgit.util.RawParseUtils;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
 * resolved, so such a commit is never published.
 */
public final class BaseMerge {

    /** In the workspace's git directory: the files that conflicted, one per line; empty when none did. */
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
            writeList(repository, workspace, baseTip, conflicts);
        }
    }

    /** Whether a line of {@code content} is the end mark of a conflict this merge of {@code baseTip} wrote. */
    static boolean hasMarks(byte[] content, String baseTip) {
        byte[] mark = (">>>>>>> " + label(baseTip)).getBytes(StandardCharsets.US_ASCII);
        for (int line = 0; line < content.length; line = RawParseUtils.nextLF(content, line)) {
            if (RawParseUtils.match(content, line, mark) >= 0) {
                return true;
            }
        }
        return false;
    }

    /** The name the base's side carries in a conflict mark: no text a repository holds by itself looks like it. */
    private static String label(String baseTip) {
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

    private static void writeList(Repository repository, Path workspace, String baseTip, Set<String> conflicts)
            throws IOException {
        StringBuilder list = new StringBuilder();
        for (String path : conflicts) {
            Path file = workspace.resolve(path);
            boolean marked = Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && hasMarks(Files.readAllBytes(file), baseTip);
            list.append(marked ? "marks: " : "no marks: ").append(path.replaceAll("\\p{Cntrl}", "?")).append('\n');
        }
        Files.writeString(repository.getDirectory().toPath().resolve(CONFLICTS_FILE), list);
    }
}
