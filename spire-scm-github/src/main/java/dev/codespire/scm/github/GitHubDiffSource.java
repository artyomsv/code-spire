package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.IdentitySource;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.CheckAnnotation;
import dev.codespire.contract.scm.CheckLogStream;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.contract.scm.LogTail;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.PullRequestComment;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ScanningAlert;
import dev.codespire.diff.UnifiedDiffParser;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * GitHub read adapter (SCM-MAPPING §2/§3). {@code workspace}=owner, {@code slug}=repo,
 * {@code prId}=the PR number. The diff comes from the same PR URL requested with the
 * {@code application/vnd.github.diff} media type (raw unified diff), parsed by the
 * shared {@link UnifiedDiffParser}. The returned Diff carries the reviewed commit;
 * the worker's stale-run pre-check (ADR-013) guarantees current == expected.
 */
public class GitHubDiffSource implements DiffSource, IdentitySource {

    /** GitHub's own cap on the files of one compare. */
    private static final int MAX_COMPARED_FILES = 300;

    private final GitHubClient client;

    public GitHubDiffSource(GitHubClient client) {
        this.client = client;
    }

    @Override
    public ScmType type() {
        return ScmType.GITHUB;
    }

    @Override
    public String apiHost() {
        return client.apiHost(); // github.com or a GitHub Enterprise host — keyed per instance
    }

    /** GET /user — the token owner (SCM-MAPPING §GitHub); {@code id} is the stable numeric account id. */
    @Override
    public Author whoami() {
        JsonNode user = client.getJson("/user");
        String login = user.path("login").asText("");
        return Author.of(user.path("id").asText(""), login, user.path("name").asText(login));
    }

    @Override
    public void assertRepoAccessible(RepoRef repo) {
        client.getJson("/repos/" + repo.full());
    }

    @Override public String fetchBranchHead(RepoRef repo,String branch) {
        var row=client.getIdentityJson("/repos/"+repo.full()+"/branches/"+URLEncoder.encode(branch,StandardCharsets.UTF_8));
        String head=row.path("commit").path("sha").asText("");
        if(!branch.equals(row.path("name").asText()) || !head.matches("[0-9a-f]{40}|[0-9a-f]{64}"))
            throw new IllegalStateException("Current branch identity could not be verified");
        return head;
    }

    @Override
    public PullRequest fetchPullRequest(RepoRef repo, long prId) {
        JsonNode pr = client.getJson(prPath(repo, prId));
        JsonNode user = pr.path("user");
        String login = user.path("login").asText("");
        return new PullRequest(
                repo,
                prId,
                pr.path("title").asText(""),
                pr.path("body").asText(""),
                pr.path("head").path("ref").asText(""),
                pr.path("base").path("ref").asText(""),
                (pr.path("head").path("sha").asText("")),
                Author.of(user.path("id").asText(""), login, login),
                pr.path("html_url").asText(""),
                "open".equals(pr.path("state").asText()));
    }

    /**
     * The one-call diff first, so a pull request GitHub can diff reads as it always did. GitHub refuses that call
     * above 300 files or 20,000 lines; the file list, read in pages, then stands in for it
     * ({@link GitHubPullRequestFiles}).
     */
    @Override
    public Diff fetchDiff(RepoRef repo, long prId, String commit) {
        String diffText;
        try {
            diffText = client.getDiff(prPath(repo, prId));
        } catch (GitHubApiException e) {
            if (!e.isDiffTooLarge()) {
                throw e;
            }
            return new GitHubPullRequestFiles(client).read(repo, prId, commit);
        }
        List<FilePatch> files = UnifiedDiffParser.parse(diffText);
        return new Diff(commit, files, false);
    }

    /** Step 8b: conversation and inline comments, with authors, for an untrusted pull request only. */
    @Override
    public List<PullRequestComment> fetchPullRequestComments(RepoRef repo, long prId) {
        return new GitHubPullRequestComments(client).read(repo, prId);
    }

    /**
     * The reconciliation lens (prior head -> new head), same diff media type as the PR diff. It has the same size
     * refusal and no paged form with patches for every file, so a refused compare throws: both callers
     * ({@code ReconcileSteps.compareOrNull}, {@code InterHeadDiff.fetch}) then work from the whole pull request diff.
     */
    @Override
    public String fetchCompareDiff(RepoRef repo, String base, String head) {
        return client.getDiff("/repos/" + repo.full() + "/compare/" + base + "..." + head);
    }

    /** The compare answer names at most {@link #MAX_COMPARED_FILES} files and does not say that it left some out. */
    @Override
    public Optional<Map<String, String>> fetchChangedFiles(RepoRef repo, String base, String head) {
        JsonNode files = client.getJson("/repos/" + repo.full() + "/compare/" + base + "..." + head).path("files");
        if (!files.isArray() || files.size() >= MAX_COMPARED_FILES) {
            return Optional.empty();
        }
        Map<String, String> contents = new HashMap<>();
        for (JsonNode file : files) {
            String path = file.path("filename").asText("");
            String blob = "removed".equals(file.path("status").asText("")) ? "" : file.path("sha").asText(null);
            if (path.isBlank() || blob == null) {
                return Optional.empty();
            }
            contents.put(path, blob);
            // A copy keeps its source, and a rename leaves nothing at the old path unless another entry names it.
            if ("renamed".equals(file.path("status").asText("")) && file.path("previous_filename").isTextual()) {
                contents.putIfAbsent(file.path("previous_filename").asText(), "");
            }
        }
        return Optional.of(contents);
    }

    /**
     * {@code GET /repos/{owner}/{repo}/compare/{ancestor}...{head}} as JSON: {@code ancestor} is an ancestor when it is
     * the merge base. A 404 (a commit the forge no longer has) is not an ancestor.
     */
    @Override
    public Optional<Boolean> isAncestor(RepoRef repo, String ancestor, String head) {
        try {
            JsonNode compare = client.getJson("/repos/" + repo.full() + "/compare/" + ancestor + "..." + head
                    + "?per_page=1");
            String base = compare.path("merge_base_commit").path("sha").asText("");
            return base.isBlank() ? Optional.empty() : Optional.of(ancestor.equalsIgnoreCase(base));
        } catch (GitHubApiException e) {
            if (e.isNotFound()) {
                return Optional.of(false);
            }
            throw e;
        }
    }

    /**
     * {@code GET /repos/{owner}/{repo}/contents/{path}?ref={branch}} with the raw media type.
     *
     * <p>A 404 is the ordinary answer for a repository that has no such file, so it yields null rather
     * than an exception — the port's contract. Anything else is a real failure and propagates.
     */
    @Override
    public String fetchTextFileOnBranch(RepoRef repo, String branch, String path) {
        try {
            return client.getRaw("/repos/" + repo.full() + "/contents/" + encodedPath(path)
                    + "?ref=" + URLEncoder.encode(branch, StandardCharsets.UTF_8));
        } catch (GitHubApiException e) {
            if (e.isNotFound()) {
                return null;
            }
            throw e;
        }
    }

    /**
     * {@code GET /repos/{owner}/{repo}/contents/{folder}?ref={branch}}: a JSON array of the folder's entries, at most
     * 1,000, unpaged. A 404 (no folder) and a non-array answer (the path is a file) are no files; subfolders, links
     * and submodules are left out.
     */
    @Override
    public List<String> listFilesOnBranch(RepoRef repo, String branch, String folder) {
        JsonNode entries;
        try {
            entries = client.getJson("/repos/" + repo.full() + "/contents/" + encodedPath(folder)
                    + "?ref=" + URLEncoder.encode(branch, StandardCharsets.UTF_8));
        } catch (GitHubApiException e) {
            if (e.isNotFound()) {
                return List.of();
            }
            throw e;
        }
        if (entries == null || !entries.isArray()) {
            return List.of();
        }
        List<String> files = new ArrayList<>();
        for (JsonNode entry : entries) {
            if ("file".equals(entry.path("type").asText()) && !entry.path("path").asText().isEmpty()) {
                files.add(entry.path("path").asText());
            }
        }
        return files;
    }

    @Override
    public List<CheckRun> fetchCheckRuns(RepoRef repo, String commit) {
        return new GitHubCiReads(client).checkRuns(repo, commit);
    }

    @Override
    public List<CheckRun> fetchCommitStatuses(RepoRef repo, String commit) {
        return new GitHubCiReads(client).statuses(repo, commit);
    }

    @Override
    public List<String> fetchCiDefinitions(RepoRef repo, String commit) {
        return GitHubWorkflowFiles.read(client, repo, commit);
    }

    @Override
    public <T> CheckLogStream.Result<T> streamCheckLog(CheckLogStream.Request request,
            Supplier<CheckLogStream.Attempt<T>> attempts) {
        return new GitHubCiReads(client).stream(request, attempts);
    }

    @Override
    public LogTail fetchCheckLogTail(RepoRef repo, CheckRun check, int maxBytes) {
        return new GitHubCiReads(client).logTail(repo, check, maxBytes);
    }

    @Override
    public List<String> fetchDiagnosticPaths(RepoRef repo, String commit) {
        if (commit == null || !commit.matches("[a-fA-F0-9]{40}")) return null;
        JsonNode response = client.getIdentityJson("/repos/" + repo.full() + "/git/trees/" + commit + "?recursive=1");
        if (!response.path("tree").isArray() || response.path("truncated").asBoolean(true)) return null;
        List<String> paths = new ArrayList<>();
        for (JsonNode entry : response.path("tree")) {
            if ("blob".equals(entry.path("type").textValue()) && entry.path("path").isTextual())
                paths.add(entry.path("path").textValue());
        }
        return List.copyOf(paths);
    }

    @Override
    public RelatedFailures fetchRelatedFailures(RepoRef repo, String head, FailedCheck check) {
        return new GitHubRelatedFailures(client).read(repo, head, check);
    }

    @Override
    public List<CheckAnnotation> fetchCheckAnnotations(RepoRef repo, String runRef) {
        return new GitHubCiReads(client).annotations(repo, runRef);
    }

    @Override
    public List<ScanningAlert> fetchScanningAlerts(RepoRef repo, long prId) {
        return new GitHubCiReads(client).alerts(repo, prId);
    }

    /**
     * A repository path as URL path data: each segment percent-encoded, the separators kept. A path is the target
     * tree's own text (a listed rule file's name), so a {@code ?}, {@code #} or {@code &} in it must never reach the
     * query: unencoded, a name like {@code a.md?ref=other} would read another branch.
     */
    static String encodedPath(String path) {
        StringBuilder out = new StringBuilder();
        for (String segment : path.split("/", -1)) {
            if (!out.isEmpty()) {
                out.append('/');
            }
            out.append(URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20"));
        }
        return out.toString();
    }

    private String prPath(RepoRef repo, long prId) {
        return "/repos/" + repo.workspace() + "/" + repo.slug() + "/pulls/" + prId;
    }
}
