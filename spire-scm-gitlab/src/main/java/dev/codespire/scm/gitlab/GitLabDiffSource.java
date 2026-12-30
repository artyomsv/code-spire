package dev.codespire.scm.gitlab;

import com.fasterxml.jackson.databind.JsonNode;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.port.IdentitySource;
import dev.codespire.contract.port.ScmType;
import dev.codespire.contract.scm.Author;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.PullRequestComment;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.diff.UnifiedDiffParser;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * GitLab read adapter (SCM-MAPPING §2/§3). A merge request is addressed by its
 * repo-scoped {@code iid} ({@code prId}) under the URL-encoded project path
 * ({@code workspace}=top group, {@code slug}=the rest of the namespace + project,
 * which can be nested — {@code group/subgroup/project}). GitLab returns the diff
 * as per-file JSON with a header-less {@code diff} fragment, so each file is
 * wrapped in a synthesized {@code diff --git} header before the shared
 * {@link UnifiedDiffParser} runs. Anchoring an inline comment on this API needs a base/start/head
 * SHA triple rather than the head alone; the extra SHAs are read from the merge request by the
 * comment sink, so nothing provider-shaped crosses the SPI.
 */
public class GitLabDiffSource implements DiffSource, IdentitySource {

    private final GitLabClient client;

    public GitLabDiffSource(GitLabClient client) {
        this.client = client;
    }

    @Override
    public ScmType type() {
        return ScmType.GITLAB;
    }

    @Override
    public String apiHost() {
        return client.apiHost(); // gitlab.com or a self-managed host — keyed per instance
    }

    /** GET /user — the token owner (SCM-MAPPING §GitLab); {@code id} is the stable numeric account id. */
    @Override
    public Author whoami() {
        JsonNode user = client.getJson("/user");
        String username = user.path("username").asText("");
        return Author.of(user.path("id").asText(""), username, user.path("name").asText(username));
    }

    @Override
    public void assertRepoAccessible(RepoRef repo) {
        client.getJson("/projects/" + encodedProject(repo));
    }

    @Override public String fetchBranchHead(RepoRef repo,String branch) {
        var row=client.getJson("/projects/"+encodedProject(repo)+"/repository/branches/"+URLEncoder.encode(branch,StandardCharsets.UTF_8));
        String head=row.path("commit").path("id").asText("");
        if(!branch.equals(row.path("name").asText()) || !head.matches("[0-9a-f]{40}|[0-9a-f]{64}"))
            throw new IllegalStateException("Current branch identity could not be verified");
        return head;
    }

    @Override
    public PullRequest fetchPullRequest(RepoRef repo, long prId) {
        JsonNode mr = client.getJson(mrPath(repo, prId));
        return new PullRequest(
                repo,
                prId,
                mr.path("title").asText(""),
                mr.path("description").asText(""),
                mr.path("source_branch").asText(""),
                mr.path("target_branch").asText(""),
                headSha(mr.path("diff_refs")),
                author(mr.path("author")),
                mr.path("web_url").asText(""),
                "opened".equals(mr.path("state").asText()));
    }

    @Override
    public Diff fetchDiff(RepoRef repo, long prId, String commit) {
        // /changes returns the file diffs AND diff_refs in one call, and is
        // available on every GitLab version (including self-managed) — the
        // three SHAs are required to post inline discussions.
        JsonNode changes = client.getJson(mrPath(repo, prId) + "/changes");
        List<FilePatch> files = UnifiedDiffParser.parse(synthesizeUnifiedDiff(changes.path("changes")));
        return new Diff(headSha(changes.path("diff_refs")), files,
                changes.path("overflow").asBoolean(false));
    }

    /** Step 8b: the merge request's notes, with authors, for an untrusted merge request only. */
    @Override
    public List<PullRequestComment> fetchPullRequestComments(RepoRef repo, long prId) {
        return new GitLabMergeRequestComments(client).read(repo, prId);
    }

    /**
     * {@code GET /projects/{id}/repository/merge_base?refs[]={ancestor}&refs[]={head}}: {@code ancestor} is an ancestor
     * when it is the merge base. A 404 (a commit GitLab cannot find) is not an ancestor; any other error is thrown.
     */
    @Override
    public Optional<Boolean> isAncestor(RepoRef repo, String ancestor, String head) {
        try {
            JsonNode base = client.getJson("/projects/" + encodedProject(repo) + "/repository/merge_base?refs%5B%5D="
                    + ancestor + "&refs%5B%5D=" + head);
            String id = base.path("id").asText("");
            return id.isBlank() ? Optional.empty() : Optional.of(ancestor.equalsIgnoreCase(id));
        } catch (GitLabApiException e) {
            if (e.status() == 404) {
                return Optional.of(false);
            }
            throw e; // a 400 may be a proxy that rejects the refs[] query: unknown, so the caller compares anyway
        }
    }

    /**
     * The reconciliation lens (prior head -> new head). GitLab's compare endpoint
     * returns per-file {@code diffs[]} the same header-less shape as {@code /changes},
     * so each entry is wrapped with a minimal {@code ---}/{@code +++} pair rather than
     * the full {@code diff --git} header — enough for the shared parser's hunk reader.
     */
    /**
     * Compare's {@code diffs[]} carries the same header-less fragments as the MR's {@code changes[]},
     * so it needs the same {@code diff --git} header re-attached — {@link #synthesizeUnifiedDiff} is
     * that logic. Emitting only {@code ---}/{@code +++} produced a string that LOOKS like a diff and
     * parses to ZERO files, because the shared parser keys on the {@code diff --git} line. Everything
     * reading this diff as text (the reconcile prompt) worked; everything parsing it silently saw an
     * empty change set — which downgraded every STILL_OPEN verdict to UNCHANGED on GitLab alone, so an
     * author who partly fixed a finding was never told what remained.
     */
    @Override
    public String fetchCompareDiff(RepoRef repo, String base, String head) {
        String path = "/projects/" + encodedProject(repo) + "/repository/compare?from=" + base + "&to=" + head;
        JsonNode compare = client.getJson(path);
        if (isIncomplete(compare)) {
            return null; // the port's "cannot compare": callers fall back to the full diff and bound nothing
        }
        return synthesizeUnifiedDiff(compare.path("diffs"));
    }

    /**
     * A compare that timed out lists only some files, and a file GitLab left out comes with an empty {@code diff}:
     * flagged {@code too_large} or {@code collapsed} from GitLab 18.4, unflagged before it (17.x prunes an oversized
     * patch to an empty string). Read as text, any of these looks like "this did not change", which would let a
     * re-review drop real findings and reconcile miss a fix. So an incomplete compare is no compare. Only an
     * unflagged deletion may have an empty diff and still be complete: it has no new-side lines. A rename may not,
     * because an edited rename whose patch was pruned arrives exactly like a pure one, and the compare carries no
     * blob ids to tell them apart; a pure rename therefore costs the round its bound, which fails open.
     */
    static boolean isIncomplete(JsonNode compare) {
        if (compare.path("compare_timeout").asBoolean(false) || !compare.path("diffs").isArray()) {
            return true;
        }
        for (JsonNode change : compare.path("diffs")) {
            if (change.path("diff").asText("").isEmpty() && isOmitted(change)) {
                return true;
            }
        }
        return false;
    }

    /** An empty diff means left out, unless the entry is an unflagged deletion. */
    private static boolean isOmitted(JsonNode change) {
        boolean isFlagged = change.path("too_large").asBoolean(false) || change.path("collapsed").asBoolean(false);
        return isFlagged || !change.path("deleted_file").asBoolean(false);
    }

    /**
     * GitLab's {@code changes[].diff} is a header-less unified-diff fragment plus
     * out-of-band path/flags fields. Re-attach a {@code diff --git} header (and
     * the add/delete/rename markers) so the shared parser recognises each file
     * and derives its change type.
     */
    private static String synthesizeUnifiedDiff(JsonNode changesArray) {
        StringBuilder sb = new StringBuilder();
        for (JsonNode change : changesArray) {
            String oldPath = change.path("old_path").asText("");
            String newPath = change.path("new_path").asText(oldPath);
            sb.append("diff --git a/").append(oldPath).append(" b/").append(newPath).append('\n');
            if (change.path("new_file").asBoolean(false)) {
                sb.append("new file mode 100644\n");
            } else if (change.path("deleted_file").asBoolean(false)) {
                sb.append("deleted file mode 100644\n");
            } else if (change.path("renamed_file").asBoolean(false)) {
                sb.append("rename from ").append(oldPath).append("\nrename to ").append(newPath).append('\n');
            }
            String diff = change.path("diff").asText("");
            sb.append(diff);
            if (!diff.isEmpty() && !diff.endsWith("\n")) {
                sb.append('\n');
            }
        }
        return sb.toString();
    }

    /** The reviewed head. The base/start SHAs this API also wants are the sink's to fetch. */
    private static String headSha(JsonNode refs) {
        return nullIfBlank(refs.path("head_sha").asText(""));
    }

    private static Author author(JsonNode user) {
        String username = user.path("username").asText("");
        return Author.of(user.path("id").asText(""), username, user.path("name").asText(username));
    }

    private static String nullIfBlank(String value) {
        return value == null || value.isBlank() ? null : value;
    }

    /** {@code /projects/{url-encoded namespace/project}/merge_requests/{iid}}. */
    static String mrPath(RepoRef repo, long prId) {
        return "/projects/" + encodedProject(repo) + "/merge_requests/" + prId;
    }

    /**
     * {@code GET /projects/{enc}/repository/files/{enc-path}/raw?ref={branch}}.
     *
     * <p>The file path is URL-encoded too — GitLab addresses a file the same way it addresses a
     * project, so {@code docs/rules.md} must arrive as {@code docs%2Frules.md} rather than as extra
     * path segments. A 404 means the repository has no such file, the ordinary case, so it yields
     * null; anything else propagates.
     */
    @Override
    public String fetchTextFileOnBranch(RepoRef repo, String branch, String path) {
        try {
            return client.getText("/projects/" + encodedProject(repo) + "/repository/files/"
                    + URLEncoder.encode(path, StandardCharsets.UTF_8).replace("+", "%20") // a path: %20
                    + "/raw?ref=" + URLEncoder.encode(branch, StandardCharsets.UTF_8));
        } catch (GitLabApiException e) {
            if (e.isNotFound()) {
                return null;
            }
            throw e;
        }
    }

    /** Pages of a folder listing walked at most; 1,000 entries is far beyond a rules folder. */
    static final int TREE_MAX_PAGES = 10;
    private static final int TREE_PAGE_SIZE = 100;

    /**
     * {@code GET /projects/{enc}/repository/tree?path={folder}&ref={branch}}, paged. Only {@code blob} entries are
     * files; a {@code tree} (subfolder) or {@code commit} (submodule) is left out. A 404 (no such folder) is no files.
     */
    @Override
    public List<String> listFilesOnBranch(RepoRef repo, String branch, String folder) {
        String path = "/projects/" + encodedProject(repo) + "/repository/tree?path="
                + URLEncoder.encode(folder, StandardCharsets.UTF_8) + "&ref=" + URLEncoder.encode(branch, StandardCharsets.UTF_8)
                + "&per_page=" + TREE_PAGE_SIZE + "&page=";
        List<String> files = new ArrayList<>();
        for (int page = 1; page <= TREE_MAX_PAGES; page++) {
            JsonNode entries;
            try {
                entries = client.getJson(path + page);
            } catch (GitLabApiException e) {
                if (e.isNotFound()) {
                    return files;
                }
                throw e;
            }
            if (entries == null || !entries.isArray()) {
                return files;
            }
            for (JsonNode entry : entries) {
                if ("blob".equals(entry.path("type").asText()) && !entry.path("path").asText().isEmpty()) {
                    files.add(entry.path("path").asText());
                }
            }
            if (entries.size() < TREE_PAGE_SIZE) {
                break;
            }
        }
        return files;
    }

    /** GitLab addresses a project by its URL-encoded {@code namespace/project} path. */
    private static String encodedProject(RepoRef repo) {
        return URLEncoder.encode(repo.full(), StandardCharsets.UTF_8);
    }
}
