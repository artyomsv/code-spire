package dev.codespire.contract.port;

import dev.codespire.contract.scm.RepoRef;

import java.util.List;
import java.util.Set;

/**
 * Lands a delivered pull request: reads its land state, reads the merge methods the repository
 * allows, merges it at an exact head and deletes its branch after reading it at an exact sha. A
 * forge without an implementation is unavailable, which is what makes land
 * {@code capability_unavailable} there.
 *
 * <p>A client-error answer from {@link #merge} is definite; a server error and an I/O failure are
 * {@link MergeOutcome.Uncertain}, and an uncertain merge is recovered by {@link #read}, never by
 * sending the merge again.
 *
 * <p>{@link #deleteBranch} is not a compare-and-swap where the forge offers none: a push landing
 * between its read and its delete can be deleted with the branch. Callers must not rely on it to
 * stop a late push.
 */
public interface PullRequestLander {
    enum MergeMethod { MERGE, SQUASH, REBASE }

    /** NOT_CODE outranks FAILED outranks PENDING outranks PASSED; an empty set of checks is PASSED. */
    enum Checks { PASSED, PENDING, FAILED, NOT_CODE }

    /** The most failed checks a {@link CheckSummary} names; a summary with this many may have more. */
    int MAX_FAILED_CHECKS = 20;

    /**
     * One failed or not-code check. {@code annotations} are read for failed check runs only. {@code logRef} is the
     * forge's handle on this very check's log ({@code DiffSource.fetchCheckLogTail}), so no reader has to find the check
     * again by its name, which another app's check may share; null when it has no log to read. {@code runRef} is the
     * handle on its annotations ({@code DiffSource.fetchCheckAnnotations}); null for a commit status, which has none.
     */
    record FailedCheck(String name, String conclusion, String title, String summary, List<String> annotations,
                       String logRef, String runRef) {
        public FailedCheck {
            annotations = List.copyOf(annotations);
        }

        public FailedCheck(String name, String conclusion, String title, String summary, List<String> annotations) {
            this(name, conclusion, title, summary, annotations, null, null);
        }

        /** A check whose annotations no reader can ask for. */
        public FailedCheck(String name, String conclusion, String title, String summary, List<String> annotations, String logRef) {
            this(name, conclusion, title, summary, annotations, logRef, null);
        }
    }

    /** {@code failed} is capped in count ({@link #MAX_FAILED_CHECKS}) and size; {@code done} counts entries that are not pending. */
    record CheckSummary(Checks state, int done, int total, List<FailedCheck> failed) {
        public CheckSummary {
            failed = List.copyOf(failed);
        }
    }

    /**
     * {@code mergedBy} is the stable provider id of the account the forge names as the merger, never
     * the webhook sender. {@code mergeable} is null while the forge computes it, and
     * {@code mergeableState} is passed through verbatim ({@code unknown} included).
     */
    record LandState(String state, boolean merged, String mergeCommitSha, String mergedBy, String headSha,
                     String headBranch, String baseBranch, String baseSha, Boolean mergeable, String mergeableState,
                     CheckSummary checks) {}

    /** {@code checked} is false when the repository did not report its merge settings. */
    record AllowedMethods(boolean checked, Set<MergeMethod> allowed) {
        public AllowedMethods {
            allowed = Set.copyOf(allowed);
        }
    }

    /** A merge of {@code pullRequest} only while its head is {@code expectedHead}, with {@code method}. */
    record MergeRequest(long pullRequest, String expectedHead, MergeMethod method) {}

    sealed interface MergeOutcome {
        record Merged(String sha) implements MergeOutcome {}
        /** 409: the head or the base moved; the caller re-reads. */
        record HeadConflict(String message) implements MergeOutcome {}
        /** Any other status below 500, a refused redirect included: definite, the forge merged nothing. */
        record Refused(int status, String message) implements MergeOutcome {}
        /** A 5xx or an I/O failure: the merge may or may not have happened. */
        record Uncertain(String cause) implements MergeOutcome {}
    }

    enum BranchDeletion { DELETED, ABSENT, STILL_PRESENT, MOVED }

    default boolean available() { return false; }

    default LandState read(RepoRef repo, long pullRequest) {
        throw new UnsupportedOperationException("land unavailable");
    }

    /** Which checks of a head a review waits for: a repository's choice under "After checks finish". */
    enum CheckScope {
        /** The checks the forge requires for the pull request; every check when it requires none. */
        REQUIRED,
        /** Every check reported on the head, plus every required check that has not reported yet. */
        ALL
    }

    /**
     * The pull request with the checks a review counts. {@code counted} is the set actually counted: {@code ALL} for a
     * {@code REQUIRED} read of a pull request that requires no check (the fallback). {@code missing} names the required
     * checks the target branch expects that have not reported on the head; each is counted pending in
     * {@code pullRequest.checks()}: in its total, never in done or failed.
     */
    record ReviewChecks(LandState pullRequest, CheckScope counted, List<String> missing) {
        public ReviewChecks {
            missing = List.copyOf(missing);
        }
    }

    /** What a review wait asks for: the checks of {@code head} on one pull request, in {@code scope}. */
    record ReviewRead(RepoRef repo, long pullRequest, String head, CheckScope scope) {
    }

    /**
     * The pull request with the checks a review waits for. The merge fields may be null. Only the review wait reads
     * it; the land path sees every check. A forge with no notion of required checks counts every check.
     */
    default ReviewChecks readForReview(ReviewRead read) {
        return new ReviewChecks(read(read.repo(), read.pullRequest()), CheckScope.ALL, List.of());
    }

    default AllowedMethods allowedMethods(RepoRef repo) {
        throw new UnsupportedOperationException("land unavailable");
    }

    default MergeOutcome merge(RepoRef repo, MergeRequest request) {
        throw new UnsupportedOperationException("land unavailable");
    }

    default BranchDeletion deleteBranch(RepoRef repo, String branch, String expectedSha) {
        throw new UnsupportedOperationException("land unavailable");
    }
}
