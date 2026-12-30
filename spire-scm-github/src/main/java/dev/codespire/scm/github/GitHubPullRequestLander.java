package dev.codespire.scm.github;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import dev.codespire.contract.port.CheckReruns;
import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.contract.scm.RepoRef;

import java.io.UncheckedIOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Lands a pull request on GitHub. Every read goes through {@link GitHubClient#getIdentityJson}, so
 * no redirected foreign origin can supply the state a merge or a branch delete is decided on.
 *
 * <ul>
 *   <li>{@link #read}: {@code GET /pulls/{n}}, then the head's {@code statuses[]} and every page of
 *   its check runs, without a cancelled run that a newer run of the same check replaced
 *   ({@link SupersededCancellations}, which reads the head's workflow runs only when a run was cancelled), reduced
 *   by {@link GitHubCheckReduction} (A4).
 *   Annotations are read for failed check runs only.</li>
 *   <li>{@link #merge}: {@code PUT /pulls/{n}/merge} with {@code sha} and {@code merge_method}. A 4xx
 *   is definite; a 5xx and an I/O failure, an unreadable response included, are uncertain (A5).</li>
 *   <li>{@link #deleteBranch}: reads the ref and sends the {@code DELETE} only when it read the
 *   expected sha; after any answer but 204 the ref is read again, and only its absence counts as gone
 *   (A13). GitHub's ref {@code DELETE} takes no expected sha, so this is check-then-act: a push that
 *   lands between the read and the {@code DELETE} is deleted with the branch (UNVERIFIED §E).</li>
 * </ul>
 */
public final class GitHubPullRequestLander implements PullRequestLander {
    /** Mirrors the approval source: a full last page at the cap cannot prove the history complete. */
    static final int CHECK_RUN_PAGES = GitHubHeadChecks.CHECK_RUN_PAGES;
    private static final Pattern SHA = Pattern.compile("[0-9a-f]{40}");
    /** GitHub's merge state of a pull request that conflicts with its base. */
    static final String DIRTY = "dirty";
    /** The merge states whose land fix merges the base branch. */
    private static final Set<String> MERGES_BASE = Set.of(DIRTY, "behind");

    private final GitHubClient client;
    private final GitHubOnePullRequest pulls;

    public GitHubPullRequestLander(GitHubClient client) {
        this.client = client;
        this.pulls = new GitHubOnePullRequest(client);
    }

    @Override
    public boolean available() {
        return true;
    }

    /** {@link GitHubOpenPullRequests}: every page of the list, or no answer. */
    @Override
    public OpenPullRequests openPullRequests(RepoRef repo) {
        return new GitHubOpenPullRequests(client, GitHubOpenPullRequests.LIMIT).read(repo);
    }

    @Override
    public PullRequestPhase phaseOf(RepoRef repo, long pullRequest) {
        return pulls.phaseOf(repo, pullRequest, GitHubOnePullRequest.LIMIT);
    }

    @Override
    public LandState read(RepoRef repo, long pullRequest) {
        JsonNode pull = pulls.read(repo, pullRequest);
        CheckSummary checks = checks(repo, headOf(pull));
        if (MERGES_BASE.contains(pull.path("mergeable_state").asText(""))) return landState(onCurrentBase(repo, pull), checks);
        return landState(atBaseTip(repo, pull, checks), checks);
    }

    /** One request. */
    @Override
    public LandState readForDisplay(RepoRef repo, long pullRequest) {
        return landState(pulls.read(repo, pullRequest), null);
    }

    /**
     * A land fix merges the base branch, so it needs its commit of now, as {@link #atBaseTip} says for a review. For an open
     * pull request a branch that is not found fails the read, which land tries again: GitHub's older commit would leave the
     * conflict there. A closed one is not fixed, and its base may be gone for good, so it is read as it is.
     */
    private JsonNode onCurrentBase(RepoRef repo, JsonNode pull) {
        if (!"open".equals(text(pull.path("state"))) || !(pull.path("base") instanceof ObjectNode base)) return pull;
        String branch = base.path("ref").asText("");
        String tip = refSha(repo, encodeBranch(branch));
        if (tip == null) {
            throw new IllegalStateException("GitHub has no base branch " + branch + " in " + repo.full()
                    + ", so the commit a land fix must merge is not known");
        }
        base.put("sha", tip);
        return pull;
    }

    /**
     * {@link GitHubRollupChecks}: the checks of the read's scope, with every required check that has not reported
     * counted pending (artyomsv/code-spire#627). A rollup query GitHub refuses for good is read by REST instead, with
     * the requirements read the same way ({@link GitHubReviewFallback}); any other failure fails the read, a
     * requirement lookup's included.
     */
    @Override
    public ReviewChecks readForReview(ReviewRead read) {
        requirePullRequest(read.pullRequest());
        requireSha(read.head());
        try {
            return GitHubRollupChecks.read(client,
                    new GitHubRollupChecks.Target(read.repo(), read.pullRequest(), read.head()), read.scope());
        } catch (GitHubGraphQlException answered) {
            if (!answered.isRefusal()) throw answered;
        } catch (GitHubApiException failure) {
            if (!GitHubHeadChecks.lastingRefusal(failure)) throw failure;
        }
        return readByRest(read);
    }

    /**
     * The REST fallback; an incomplete check read decides nothing, so its branch's requirements are not asked. Nothing
     * more is asked of a merged or closed pull request either, as {@link GitHubRollupChecks} says.
     */
    private ReviewChecks readByRest(ReviewRead read) {
        JsonNode pull = pulls.readWithPhase(read.repo(), read.pullRequest());
        if (GitHubOnePullRequest.phaseIn(pull).ended()) {
            return new ReviewChecks(landState(pull, GitHubCheckReduction.incomplete(GitHubRollupChecks.NONE_COUNTED)),
                    read.scope(), List.of());
        }
        GitHubHeadChecks.Read checks = GitHubHeadChecks.read(client, read.repo(), headOf(pull));
        if (!checks.complete()) {
            CheckSummary all = GitHubCheckReduction.reduce(checks.statuses(), checks.runs());
            return new ReviewChecks(landState(atBaseTip(read.repo(), pull, null), GitHubCheckReduction.incomplete(all)), read.scope(), List.of());
        }
        String branch = pull.path("base").path("ref").asText("");
        GitHubReviewFallback.Counted counted = GitHubReviewFallback.count(client,
                new GitHubReviewFallback.Ask(read.repo(), branch, read.scope()), checks);
        CheckSummary reduced = GitHubCheckReduction.reduce(counted.statuses(), counted.runs(),
                run -> annotations(read.repo(), run));
        return new ReviewChecks(landState(atBaseTip(read.repo(), pull, reduced), reduced), counted.set(), counted.missing());
    }

    /** A repair needs the live branch even for a clean merge. Never keep the last push's sha on a missing ref. */
    private JsonNode atBaseTip(RepoRef repo, JsonNode pull, CheckSummary counted) {
        boolean dirty = DIRTY.equals(text(pull.path("mergeable_state")));
        if (!"open".equals(text(pull.path("state"))) || !(pull.path("base") instanceof ObjectNode base)
                || !dirty && (counted == null || counted.failed().stream().noneMatch(FailedCheck::describedStatus))) return pull;
        String branch = base.path("ref").asText("");
        String tip = null;
        if (!branch.isBlank()) {
            try {
                tip = refSha(repo, encodeBranch(branch));
            } catch (GitHubApiException unavailable) {
                // The check verdict is still valid. Leave the repair unpinned so its next sweep reads again.
            }
        }
        base.put("sha", tip == null ? "" : tip);
        return pull;
    }

    private static String headOf(JsonNode pull) {
        return pull.path("head").path("sha").asText("");
    }

    private static LandState landState(JsonNode pull, CheckSummary checks) {
        boolean merged = pull.path("merged").asBoolean(false);
        JsonNode mergeable = pull.path("mergeable");
        JsonNode draft = pull.path("draft");
        return new LandState(pull.path("state").asText(""), merged,
                merged ? text(pull.path("merge_commit_sha")) : null,
                merged ? text(pull.path("merged_by").path("id")) : null,
                headOf(pull), pull.path("head").path("ref").asText(""), pull.path("base").path("ref").asText(""),
                pull.path("base").path("sha").asText(""),
                mergeable.isBoolean() ? Boolean.valueOf(mergeable.asBoolean()) : null,
                text(pull.path("mergeable_state")), checks, draft.isBoolean() ? Boolean.valueOf(draft.asBoolean()) : null,
                GitHubPullRequestSize.of(pull), GitHubPullRequestSize.headingOf(pull));
    }

    /** {@link GitHubMergeBlocks}: each rule is read on its own, and one that cannot be read is named as unread. */
    @Override
    public MergeBlocks blocks(RepoRef repo, long pullRequest, LandState state) {
        requirePullRequest(pullRequest);
        return new GitHubMergeBlocks(client, new GitHubMergeBlocks.Target(repo, pullRequest, state.baseBranch(), state.headSha()),
                () -> readForReview(new ReviewRead(repo, pullRequest, state.headSha(), CheckScope.REQUIRED))).read();
    }

    @Override
    public CheckReruns checkReruns() {
        return new GitHubCheckReruns(client);
    }

    @Override
    public AllowedMethods allowedMethods(RepoRef repo) {
        JsonNode repository = client.getIdentityJson(repoPath(repo));
        Map<String, MergeMethod> flags = Map.of("allow_merge_commit", MergeMethod.MERGE,
                "allow_squash_merge", MergeMethod.SQUASH, "allow_rebase_merge", MergeMethod.REBASE);
        Set<MergeMethod> allowed = EnumSet.noneOf(MergeMethod.class);
        for (Map.Entry<String, MergeMethod> flag : flags.entrySet()) {
            JsonNode value = repository.path(flag.getKey());
            // The flags are only reported to an account with push access; an absent one proves nothing.
            if (!value.isBoolean()) return new AllowedMethods(false, Set.of());
            if (value.asBoolean()) allowed.add(flag.getValue());
        }
        return new AllowedMethods(true, allowed);
    }

    @Override
    public MergeOutcome merge(RepoRef repo, MergeRequest request) {
        requirePullRequest(request.pullRequest());
        requireSha(request.expectedHead());
        String path = repoPath(repo) + "/pulls/" + request.pullRequest() + "/merge";
        try {
            JsonNode response = client.putJson(path,
                    Map.of("sha", request.expectedHead(), "merge_method", request.method().name().toLowerCase(Locale.ROOT)));
            String sha = response.path("sha").asText("");
            if (!SHA.matcher(sha).matches()) return new MergeOutcome.Uncertain("merge answer carried no merge sha");
            return new MergeOutcome.Merged(sha);
        } catch (GitHubApiException e) {
            if (e.status() == 409) return new MergeOutcome.HeadConflict(GitHubErrorMessage.of(e));
            // A gateway answer is a lost answer: GitHub can finish the merge after its edge gives up.
            if (e.status() >= 500) return new MergeOutcome.Uncertain("HTTP " + e.status());
            return new MergeOutcome.Refused(e.status(), GitHubErrorMessage.of(e));
        } catch (UncheckedIOException e) {
            return new MergeOutcome.Uncertain(e.getMessage());
        }
    }

    @Override
    public BranchDeletion deleteBranch(RepoRef repo, String branch, String expectedSha) {
        requireSha(expectedSha);
        String encoded = encodeBranch(branch);
        String found = refSha(repo, encoded);
        if (found == null) return BranchDeletion.ABSENT;
        if (!expectedSha.equals(found)) return BranchDeletion.MOVED;
        if (deleteStatus(repoPath(repo) + "/git/refs/heads/" + encoded) == 204) return BranchDeletion.DELETED;
        // 404 and 422 answer both "already gone" and "protected", and a lost answer says nothing:
        // only a re-read of the ref can tell them apart.
        String after = refSha(repo, encoded);
        if (after == null) return BranchDeletion.ABSENT;
        return expectedSha.equals(after) ? BranchDeletion.STILL_PRESENT : BranchDeletion.MOVED;
    }

    /** The DELETE's status; an HTTP failure is its status and an I/O failure is 0, both re-read by the caller. */
    private int deleteStatus(String path) {
        try {
            return client.delete(path);
        } catch (GitHubApiException e) {
            return e.status();
        } catch (UncheckedIOException e) {
            return 0;
        }
    }

    private CheckSummary checks(RepoRef repo, String headSha) {
        GitHubHeadChecks.Read read = GitHubHeadChecks.read(client, repo, headSha);
        CheckSummary reduced = GitHubCheckReduction.reduce(read.statuses(), read.runs(), run -> annotations(repo, run));
        return read.complete() ? reduced : GitHubCheckReduction.incomplete(reduced);
    }

    private List<String> annotations(RepoRef repo, JsonNode run) {
        return GitHubAnnotationLines.of(client.getIdentityJson(repoPath(repo) + "/check-runs/" + run.path("id").asLong()
                + "/annotations?per_page=" + GitHubCheckReduction.MAX_ANNOTATIONS));
    }

    /** The ref's sha, or null when GitHub says it does not exist. */
    private String refSha(RepoRef repo, String encodedBranch) {
        try {
            JsonNode ref = client.getIdentityJson(repoPath(repo) + "/git/ref/heads/" + encodedBranch);
            String sha = ref.path("object").path("sha").asText("");
            if (!SHA.matcher(sha).matches()) throw new IllegalStateException("Branch ref carried no sha");
            return sha;
        } catch (GitHubApiException e) {
            if (e.status() == 404) return null;
            throw e;
        }
    }

    private static String repoPath(RepoRef repo) {
        return "/repos/" + repo.full();
    }

    private static String encodeBranch(String branch) {
        if (branch == null || branch.isBlank() || branch.startsWith("/") || branch.endsWith("/") || branch.contains("..")) {
            throw new IllegalArgumentException("A branch name is required");
        }
        List<String> segments = new ArrayList<>();
        for (String segment : branch.split("/")) {
            segments.add(URLEncoder.encode(segment, StandardCharsets.UTF_8).replace("+", "%20"));
        }
        return String.join("/", segments);
    }

    private static void requirePullRequest(long pullRequest) {
        if (pullRequest < 1) throw new IllegalArgumentException("A pull request number is required");
    }

    private static void requireSha(String sha) {
        if (sha == null || !SHA.matcher(sha).matches()) throw new IllegalArgumentException("A full commit sha is required");
    }

    private static String text(JsonNode node) {
        return node.isNull() || node.isMissingNode() ? null : node.asText();
    }
}
