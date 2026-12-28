package dev.codespire.contract.port;

import dev.codespire.contract.scm.RepoRef;

import java.time.Instant;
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

    /**
     * {@code failed} is capped in count ({@link #MAX_FAILED_CHECKS}) and size; {@code done} counts entries that are not
     * pending. {@code inconclusive} counts the ones among them that ended without a verdict, such as a skipped check: they
     * hold nothing back, and they prove nothing.
     */
    record CheckSummary(Checks state, int done, int total, List<FailedCheck> failed, int inconclusive) {
        public CheckSummary {
            failed = List.copyOf(failed);
        }

        /** Every check that ended without a failure succeeded. */
        public CheckSummary(Checks state, int done, int total, List<FailedCheck> failed) {
            this(state, done, total, failed, 0);
        }

        /** Whether no check failed and at least one really succeeded. */
        public boolean hasSuccess() {
            return failed.isEmpty() && done > inconclusive;
        }
    }

    /**
     * {@code mergedBy} is the stable provider id of the account the forge names as the merger, never
     * the webhook sender. {@code mergeable} is null while the forge computes it, and
     * {@code mergeableState} is passed through verbatim ({@code unknown} included). {@code draft} is null when the
     * read does not say, and {@code size} when it does not say how big the pull request is.
     */
    record LandState(String state, boolean merged, String mergeCommitSha, String mergedBy, String headSha,
                     String headBranch, String baseBranch, String baseSha, Boolean mergeable, String mergeableState,
                     CheckSummary checks, Boolean draft, Size size) {
        /** A read that does not say how big the pull request is. */
        public LandState(String state, boolean merged, String mergeCommitSha, String mergedBy, String headSha,
                         String headBranch, String baseBranch, String baseSha, Boolean mergeable, String mergeableState,
                         CheckSummary checks, Boolean draft) {
            this(state, merged, mergeCommitSha, mergedBy, headSha, headBranch, baseBranch, baseSha, mergeable, mergeableState,
                    checks, draft, null);
        }

        /** A read that does not say whether the pull request is a draft. */
        public LandState(String state, boolean merged, String mergeCommitSha, String mergedBy, String headSha,
                         String headBranch, String baseBranch, String baseSha, Boolean mergeable, String mergeableState,
                         CheckSummary checks) {
            this(state, merged, mergeCommitSha, mergedBy, headSha, headBranch, baseBranch, baseSha, mergeable, mergeableState,
                    checks, null, null);
        }
    }

    /** How big a pull request is and when it was opened; {@code openedAt} is null when the forge did not say. */
    record Size(int additions, int deletions, int changedFiles, int commits, Instant openedAt) {}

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

    /** A rule of the forge that holds a merge back until a person acts. */
    enum BlockRule {
        /** Conversations on the pull request that nobody resolved. */
        UNRESOLVED_THREADS,
        /** A reviewer asked for changes and has not approved since. */
        CHANGES_REQUESTED,
        /** An approving review that counts is missing. */
        MISSING_APPROVAL,
        /** A code owner's approval may be missing. */
        CODE_OWNER,
        /** A required check that failed, or that never reported on the head. */
        REQUIRED_CHECK,
        /** Another rule of the target branch; the forge does not say whether the pull request meets it. */
        BRANCH_RULES
    }

    /** What a block names: a thread, a person, a check or a rule. {@code url} is null when there is nothing to open. */
    record BlockItem(String name, String url) {}

    /** The most items a {@link Block} names; {@code have} still counts every thread. */
    int MAX_BLOCK_ITEMS = 20;

    /**
     * One rule that stands in the way. {@code required} is false when the forge did not say that the target branch
     * requires it, or that the pull request lacks it: it may be the cause and is not known to be. {@code have} counts the open threads, or the approvals
     * given; {@code need} is the approvals asked for. Both are null when they are not known.
     */
    record Block(BlockRule rule, boolean required, Integer have, Integer need, List<BlockItem> items) {
        public Block {
            items = List.copyOf(items.size() > MAX_BLOCK_ITEMS ? items.subList(0, MAX_BLOCK_ITEMS) : items);
        }
    }

    /**
     * Why the forge does not merge. {@code unread} names the rules nobody could read: they are never evidence that the
     * rule is met. Both lists empty means that no rule read here explains the refusal, not that nothing blocks.
     */
    record MergeBlocks(List<Block> found, List<BlockRule> unread) {
        public MergeBlocks {
            found = List.copyOf(found);
            unread = List.copyOf(unread);
        }

        /** Nothing could be read: the honest answer of a forge or a call that cannot say. */
        public static MergeBlocks unreadable() {
            return new MergeBlocks(List.of(), List.of(BlockRule.values()));
        }
    }

    enum BranchDeletion { DELETED, ABSENT, STILL_PRESENT, MOVED }

    /** Where a pull request is, as the forge says it. UNKNOWN is an answer nobody may act on. */
    enum PullRequestPhase {
        OPEN, MERGED, CLOSED, UNKNOWN;

        /** From a read's own fields: only the word {@code closed} is a close, so an odd or empty answer ends nothing. */
        public static PullRequestPhase of(String state, boolean merged) {
            if (merged) return MERGED;
            if ("closed".equalsIgnoreCase(state)) return CLOSED;
            return "open".equalsIgnoreCase(state) ? OPEN : UNKNOWN;
        }

        public boolean ended() {
            return this == MERGED || this == CLOSED;
        }
    }

    /**
     * The numbers of a repository's open pull requests. Only a {@code COMPLETE} list says anything about a number that
     * is not in it, and even then only "ask for this one": a pull request can move between two pages while they are
     * read. The other answers carry no numbers.
     */
    record OpenPullRequests(Answer answer, Set<Long> numbers) {
        public enum Answer {
            /** Every page was read. */
            COMPLETE,
            /** The repository has more open pull requests than one read asks for. */
            CUT_SHORT,
            /** This forge has no such read here. */
            UNSUPPORTED
        }

        public OpenPullRequests {
            numbers = Set.copyOf(numbers);
        }

        public static OpenPullRequests complete(Set<Long> numbers) {
            return new OpenPullRequests(Answer.COMPLETE, numbers);
        }

        public static OpenPullRequests cutShort() {
            return new OpenPullRequests(Answer.CUT_SHORT, Set.of());
        }

        public static OpenPullRequests unsupported() {
            return new OpenPullRequests(Answer.UNSUPPORTED, Set.of());
        }
    }

    default boolean available() { return false; }

    /** The repository's open pull requests; a read that fails throws, and never answers with a part of the list. */
    default OpenPullRequests openPullRequests(RepoRef repo) {
        return OpenPullRequests.unsupported();
    }

    /** Where one pull request is now. Asked only of a forge that answers {@link #openPullRequests}. */
    default PullRequestPhase phaseOf(RepoRef repo, long pullRequest) {
        throw new UnsupportedOperationException("pull request phase unavailable");
    }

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

    /**
     * Which rules hold back a pull request the forge reports as blocked, {@code state} being that report. Only reads. A
     * rule that cannot be read is in {@link MergeBlocks#unread}, and this never throws for one.
     */
    default MergeBlocks blocks(RepoRef repo, long pullRequest, LandState state) {
        return MergeBlocks.unreadable();
    }

    /** Whether the failed checks of a head can run again. */
    enum RerunState {
        /** Each of them belongs to a run that has ended and that the forge can start again. */
        POSSIBLE,
        /** One of their runs has other work in progress; the forge starts it again only after that. */
        NOT_YET,
        /** One of them is no job of the forge's own CI, or it did not end by a failure or a time limit. */
        IMPOSSIBLE
    }

    /** @param runs the forge's ids of the runs to start again; empty unless {@code state} is {@code POSSIBLE} */
    record CheckRerun(RerunState state, List<String> runs) {
        public static final CheckRerun IMPOSSIBLE = new CheckRerun(RerunState.IMPOSSIBLE, List.of());

        public CheckRerun {
            runs = List.copyOf(runs);
        }
    }

    enum RerunAnswer {
        STARTED,
        /** The forge refused, and a second request gets the same answer: the account may not, or the run is too old. */
        REFUSED,
        /** No answer, or one that can change. The run may have started. */
        FAILED
    }

    /** Only reads. A read that fails throws, because it says nothing about the checks. */
    default CheckRerun rerunOf(RepoRef repo, String head, List<FailedCheck> failed) {
        return CheckRerun.IMPOSSIBLE;
    }

    /** Runs the failed jobs of {@code runs} again. STARTED when one of them did. */
    default RerunAnswer rerunFailed(RepoRef repo, List<String> runs) {
        return RerunAnswer.REFUSED;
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
