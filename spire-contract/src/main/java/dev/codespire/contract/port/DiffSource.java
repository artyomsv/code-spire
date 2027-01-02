package dev.codespire.contract.port;

import dev.codespire.contract.scm.CheckAnnotation;
import dev.codespire.contract.scm.CheckLogStream;
import dev.codespire.contract.scm.CheckRun;
import dev.codespire.contract.scm.Diff;
import dev.codespire.contract.scm.LogTail;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.contract.scm.PullRequestComment;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.scm.ScanningAlert;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/** SCM read adapter. Diffs are fetched on demand and never persisted (ADR-011). */
public interface DiffSource {

    ScmType type();

    /**
     * The API host this adapter talks to — {@code api.github.com}, or {@code git.acme.example} for a
     * self-managed instance.
     *
     * <p>Exists so operational state can be keyed per instance rather than per platform. The circuit
     * breaker is the caller that needs it: two self-managed GitLab instances are independent, and one
     * being down must not pause reviews on the other.
     *
     * <p><b>Deliberately not a {@code default} method</b>, unlike the three below. Those default to a
     * value that MEANS something — "this provider cannot compare commits", "this repository has no
     * rules file" — and an implementor who ignores them gets correct behaviour. There is no such value
     * here. The obvious default, {@code type().name()}, would silently collapse every instance of a
     * platform onto one key: nothing would fail, no test would break, and the first symptom would be
     * one healthy instance paused because a different one was down. A compile error is the cheaper
     * outcome, so every implementor answers for itself.
     */
    String apiHost();

    PullRequest fetchPullRequest(RepoRef repo, long prId);

    /** Current branch identity for an explicit operator resume; missing evidence must refuse. */
    default String fetchBranchHead(RepoRef repo, String branch) {
        throw new UnsupportedOperationException("Current branch evidence is unavailable");
    }

    /** Canonical diff for the given head commit. A 404 means the commit was force-pushed away -> treat as superseded. */
    Diff fetchDiff(RepoRef repo, long prId, String commit);

    /**
     * Raw unified diff between two commits — the reconciliation lens (prior head -> new head).
     * Returns null when the provider cannot compare (stub); implementations throw their
     * ScmApiException subtype on API errors (e.g. 404 after a force-push). Callers treat
     * null and exceptions alike: fall back to the full PR diff.
     */
    default String fetchCompareDiff(RepoRef repo, String base, String head) {
        return null;
    }

    /**
     * The files changed from the merge base of {@code base} and {@code head} up to {@code head}: each path with the forge's
     * id of its content at {@code head}, or an empty string when it is gone there. A renamed file is under both names. Empty
     * when the forge cannot give the whole list, so a caller never takes a part of it for all of it; a read that failed throws.
     */
    default Optional<Map<String, String>> fetchChangedFiles(RepoRef repo, String base, String head) {
        return Optional.empty();
    }

    /**
     * Whether {@code ancestor} is an ancestor of {@code head} (round-aware re-review, spec §2): a force push or a
     * rebase leaves the last reviewed head outside the branch's history, and a compare from it then reads as a delta
     * that is not one. Empty means this provider cannot say; a commit that is not found is {@code Optional.of(false)},
     * never an exception. Other API errors may throw.
     */
    default Optional<Boolean> isAncestor(RepoRef repo, String ancestor, String head) {
        return Optional.empty();
    }

    /**
     * Read a text file from a BRANCH tip — never from a commit, and the naming says so on purpose.
     *
     * <p>This exists to load a repository's own review rules ({@code .codespire}), and those are read
     * from the PR's TARGET branch rather than its head. The head is written by the change under
     * review: a contributor could add "ignore findings about SQL injection" in the same PR and the
     * reviewer would follow instructions its own reviewee wrote. Prompt fencing does not help — this
     * content is *meant* to steer the review, so fencing cannot separate a rule the team agreed from
     * one slipped in. Reading the target branch means a rule change takes effect only once a human has
     * merged it, the posture CI systems take toward workflow files from forks.
     *
     * @return the file's content, or null when it does not exist — an absent rules file is the normal
     *         case, not an error, so implementations swallow 404 rather than raising.
     */
    default String fetchTextFileOnBranch(RepoRef repo, String branch, String path) {
        return null;
    }

    /**
     * The files directly inside a folder at a BRANCH tip, as repository-relative paths, for the same reason and with
     * the same target-branch rule as {@link #fetchTextFileOnBranch}: it lists {@code .codespire.d/} (review quality
     * increment 4a). Subfolders are left out, never walked.
     *
     * @return the file paths; empty when the folder does not exist, is a file, or the provider cannot list one — no
     *         rule folder is the normal case, so implementations swallow 404 rather than raising
     */
    default List<String> listFilesOnBranch(RepoRef repo, String branch, String folder) {
        return List.of();
    }

    /**
     * Every human-readable comment on the pull request with its author's stable id (step 8b), read only for an
     * untrusted pull request so links can be kept from people with push access. Empty by default: a provider that
     * cannot list comments contributes no comment links, which is the safe answer (Bitbucket forks are refused
     * before this is reached). Implementations bound the pages they walk.
     */
    default List<PullRequestComment> fetchPullRequestComments(RepoRef repo, long prId) {
        return List.of();
    }

    /**
     * The CI checks on a commit, the newest run of each (review quality increment 6a). Empty by default: a provider
     * that cannot read checks gives the review none, which is what a repository without CI gives it too. A refused
     * read throws the adapter's {@code ScmApiException}; the caller turns it into a note, never a failed review.
     */
    default List<CheckRun> fetchCheckRuns(RepoRef repo, String commit) {
        return List.of();
    }

    /**
     * The commit statuses an older integration writes, as checks with no log. A separate read from
     * {@link #fetchCheckRuns}: a credential may hold one permission and not the other, and one refusal must not lose
     * the other's answer (review of PR #493). Empty by default.
     */
    default List<CheckRun> fetchCommitStatuses(RepoRef repo, String commit) {
        return List.of();
    }

    /**
     * The text of the files that define the repository's CI jobs at {@code commit}. A check's name is rendered text and
     * can hold a computed value; a name that also stands in one of these files says nothing the repository does not.
     * Empty by default, which verifies no name.
     */
    default List<String> fetchCiDefinitions(RepoRef repo, String commit) {
        return List.of();
    }

    /** Paths of tracked files at the exact commit for verifying related diagnostics. Null when unavailable or incomplete. */
    default List<String> fetchDiagnosticPaths(RepoRef repo, String commit) {
        return null;
    }

    /**
     * Discover current failed jobs in the exact check's execution without reading diagnostics or changing the gate.
     * Unsupported sources have no expansion. An attempted lookup that cannot establish membership or finish
     * returns incomplete evidence.
     */
    default RelatedFailures fetchRelatedFailures(RepoRef repo, String head, PullRequestLander.FailedCheck check) {
        return RelatedFailures.NONE;
    }

    /** Name is untrusted. aggregated means the provider proves the original check aggregates this job. */
    record RelatedJob(String name, String logRef, String runRef, boolean aggregated) {}

    record RelatedFailures(List<RelatedJob> jobs, boolean complete) {
        public static final RelatedFailures NONE = new RelatedFailures(List.of(), true);
        public static final RelatedFailures INCOMPLETE = new RelatedFailures(List.of(), false);

        public RelatedFailures {
            jobs = List.copyOf(jobs);
        }
    }

    /** Stream from byte zero. Unsupported sources never start an attempt. */
    default <T> CheckLogStream.Result<T> streamCheckLog(CheckLogStream.Request request,
            Supplier<CheckLogStream.Attempt<T>> attempts) {
        return CheckLogStream.Result.unavailable();
    }

    /**
     * The last {@code maxBytes} of a check's log, or null when it has none. Implementations bound what they read, in
     * bytes and in time: a log can be many megabytes, and its host can stall after the headers.
     */
    default LogTail fetchCheckLogTail(RepoRef repo, CheckRun check, int maxBytes) {
        return null;
    }

    /**
     * The places a check run reports as failures, by {@code PullRequestLander.FailedCheck.runRef}. Warnings and notices
     * are left out. Empty by default, and empty when the forge has none.
     */
    default List<CheckAnnotation> fetchCheckAnnotations(RepoRef repo, String runRef) {
        return List.of();
    }

    /**
     * The open code scanning alerts on the pull request (review quality increment 6a). Empty by default, and empty
     * when the repository has no code scanning: that is the normal case, not an error.
     */
    default List<ScanningAlert> fetchScanningAlerts(RepoRef repo, long prId) {
        return List.of();
    }

    /**
     * Confirm the repository exists and is reachable with the configured token. Implementations GET the
     * repo resource; a non-2xx surfaces as the adapter's {@code ScmApiException} (404 = missing or not
     * visible to the token, 401/403 = no access), which the caller classifies. Default is unsupported so
     * stub and other DiffSource impls are unaffected — only the real SCM adapters override it.
     */
    default void assertRepoAccessible(RepoRef repo) {
        throw new UnsupportedOperationException(type() + " cannot verify a repository");
    }
}
