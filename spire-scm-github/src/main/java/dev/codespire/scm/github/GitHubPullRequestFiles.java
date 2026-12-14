package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.scm.ChangeType;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.contract.scm.Hunk;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.diff.Languages;
import dev.codespire.diff.UnifiedDiffParser;

import java.util.ArrayList;
import java.util.List;

/**
 * A pull request's diff read as its file list, {@code GET /pulls/{n}/files}, page by page. GitHub refuses the
 * one-call diff above 300 files (and above 20,000 lines); this list has no such refusal and serves up to
 * {@value #PAGE_SIZE} x {@value #MAX_PAGES} files.
 *
 * <p>Paths and the kind of change come from the entry's own fields, never from diff text, so a path with a space,
 * a quote or {@code " b/"} in it needs no quoting rule. Only the entry's {@code patch} goes through
 * {@link UnifiedDiffParser}, under a fixed header.
 *
 * <p>GitHub leaves {@code patch} out for a file whose patch is too large, and for a file with no line change (a pure
 * rename, a binary file, a mode change). The entry's {@code changes} count tells them apart: lines changed and no
 * patch is a file this reader did not see, so the file is {@code tooLarge} and the diff is {@code truncated}.
 *
 * <p>The pages are separate calls, each served from the pull request as it is at that moment. A push between two
 * of them shifts every later page: a file comes twice and another never comes. So the distinct paths read are
 * counted against the pull request's own {@code changed_files}, and a difference makes the diff {@code truncated}
 * too (review of artyomsv/code-spire#548). The one-call diff is a single answer and needs no such check.
 */
final class GitHubPullRequestFiles {

    static final int PAGE_SIZE = 100;
    /** GitHub serves at most 3,000 files for one pull request. */
    static final int MAX_PAGES = 30;

    /** The header a patch is parsed under; the paths in it are never read back. */
    private static final String NEUTRAL_HEADER = "diff --git a/f b/f\n--- a/f\n+++ b/f\n";

    private final GitHubClient client;

    GitHubPullRequestFiles(GitHubClient client) {
        this.client = client;
    }

    Diff read(RepoRef repo, long prId, String commit) {
        String prPath = "/repos/" + repo.workspace() + "/" + repo.slug() + "/pulls/" + prId;
        int changedFiles = changedFilesWithinWhatGitHubServes(prPath);
        List<FilePatch> files = new ArrayList<>();
        for (int page = 1; page <= MAX_PAGES; page++) {
            JsonNode entries = client.getJson(prPath + "/files?per_page=" + PAGE_SIZE + "&page=" + page);
            for (JsonNode entry : entries) {
                files.add(filePatch(entry));
            }
            if (entries.size() < PAGE_SIZE) {
                break;
            }
        }
        boolean isIncomplete = distinctPaths(files) != changedFiles || files.stream().anyMatch(FilePatch::tooLarge);
        return new Diff(commit, files, isIncomplete);
    }

    /** A file read twice counts once, so a repeat cannot stand in for the file a shifted page lost. */
    private static long distinctPaths(List<FilePatch> files) {
        return files.stream().map(f -> f.newPath() != null ? f.newPath() : f.oldPath()).distinct().count();
    }

    /**
     * Past its ceiling the list simply ends, so a larger pull request would read as its first 3,000 files and the
     * rest would look unchanged. The pull request's own count is the only tell.
     *
     * @return the pull request's {@code changed_files}
     */
    private int changedFilesWithinWhatGitHubServes(String prPath) {
        int changedFiles = client.getJson(prPath).path("changed_files").asInt(0);
        if (changedFiles > PAGE_SIZE * MAX_PAGES) {
            // 406 is this adapter's "diff too large" (GitHubApiException.isDiffTooLarge), a terminal failure.
            throw new GitHubApiException(406, "GET", prPath + "/files", "the pull request changes " + changedFiles
                    + " files, more than the " + PAGE_SIZE * MAX_PAGES + " GitHub serves");
        }
        return changedFiles;
    }

    private static FilePatch filePatch(JsonNode entry) {
        String path = entry.path("filename").asText();
        String previousPath = entry.path("previous_filename").asText(path);
        Change change = switch (entry.path("status").asText("")) {
            case "added" -> new Change(null, path, ChangeType.ADDED);
            case "removed" -> new Change(path, null, ChangeType.DELETED);
            case "renamed" -> new Change(previousPath, path, ChangeType.RENAMED);
            case "copied" -> new Change(previousPath, path, ChangeType.COPIED);
            default -> new Change(path, path, ChangeType.MODIFIED);
        };
        List<Hunk> hunks = hunks(entry.path("patch").asText(""));
        // Lines changed and none read: a patch GitHub left out, or one that did not parse. Never "nothing changed".
        boolean isTooLarge = hunks.isEmpty() && entry.path("changes").asInt(0) > 0;
        return new FilePatch(change.oldPath(), change.newPath(), change.type(), Languages.of(path), false,
                isTooLarge, hunks);
    }

    /** Both sides of one entry and what happened between them. */
    private record Change(String oldPath, String newPath, ChangeType type) {
    }

    private static List<Hunk> hunks(String patch) {
        if (patch.isEmpty()) {
            return List.of();
        }
        List<FilePatch> parsed = UnifiedDiffParser.parse(NEUTRAL_HEADER + patch + "\n");
        return parsed.isEmpty() ? List.of() : parsed.getFirst().hunks();
    }
}
