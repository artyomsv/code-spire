package dev.codespire.revieweval;

import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.review.RuleFile;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.port.ScmType;
import dev.codespire.diff.UnifiedDiffParser;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Stream;

/**
 * One replayed head as the review worker's forge reads would see it, answered from git: the pull request's diff at
 * that head (from its merge base with the base, as a forge's pull request diff is), and the rule and agent files of
 * the target branch as of the set's base commit, the same tree the harness replay reads its rules from. Agent files
 * from {@code agentsDir}, when one is given, are added to {@code .codespire.d/} (replacing one of the same name), so a
 * run can measure agents the set's base commit does not hold.
 */
final class GitDiffSource implements DiffSource {

    private static final String FOLDER_PREFIX = RuleFile.FOLDER + "/";

    private final GitRepo git;
    private final Basis basis;
    private final Map<String, String> addedAgents;

    /** The pull request at this head, its base commit, and the agent files to add (null for none). */
    record Basis(PullRequest pr, String base, Path agentsDir) {
    }

    GitDiffSource(GitRepo git, Basis basis) {
        this.git = git;
        this.basis = basis;
        this.addedAgents = addedAgents(basis.agentsDir());
    }

    @Override
    public ScmType type() {
        return ScmType.GITHUB;
    }

    @Override
    public String apiHost() {
        return "git";
    }

    @Override
    public PullRequest fetchPullRequest(RepoRef repo, long prId) {
        return basis.pr();
    }

    @Override
    public Diff fetchDiff(RepoRef repo, long prId, String commit) {
        return new Diff(commit, UnifiedDiffParser.parse(git.diff(basis.base(), commit)), false);
    }

    /** The file at the base commit, an added agent file first; null when absent, as a forge's 404 reads. */
    @Override
    public String fetchTextFileOnBranch(RepoRef repo, String branch, String path) {
        if (addedAgents.containsKey(path)) {
            return addedAgents.get(path);
        }
        String blobId = blobIdOf(git.entry(basis.base(), path));
        return blobId == null ? null : git.blob(blobId);
    }

    /** The blob id in one {@code ls-tree -z} entry ({@code <mode> blob <id>\t<path>}); null for none or a non-blob. */
    static String blobIdOf(String entry) {
        int tab = entry.indexOf('\t');
        if (tab < 0) {
            return null;
        }
        String[] parts = entry.substring(0, tab).split(" ");
        return parts.length == 3 && "blob".equals(parts[1]) ? parts[2] : null;
    }

    /** The files directly in {@code folder} at the base commit, with the added agent files. */
    @Override
    public List<String> listFilesOnBranch(RepoRef repo, String branch, String folder) {
        String listing = git.names(basis.base(), folder + "/");
        List<String> files = new ArrayList<>(Arrays.stream(listing.split("\0")).filter(name -> !name.isEmpty())
                .toList());
        if ((folder + "/").equals(FOLDER_PREFIX)) {
            addedAgents.keySet().stream().filter(name -> !files.contains(name)).forEach(files::add);
        }
        return files;
    }

    /** The {@code .md} files directly in {@code dir}, keyed by the {@code .codespire.d/} path they stand in for. */
    static Map<String, String> addedAgents(Path dir) {
        Map<String, String> files = new TreeMap<>();
        if (dir == null) {
            return files;
        }
        try (Stream<Path> listing = Files.list(dir)) {
            for (Path file : listing.filter(Files::isRegularFile).toList()) {
                String name = file.getFileName().toString();
                if (name.toLowerCase(java.util.Locale.ROOT).endsWith(".md")) {
                    files.put(FOLDER_PREFIX + name, Files.readString(file));
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException("Could not read the agent files in " + dir, e);
        }
        return files;
    }
}
