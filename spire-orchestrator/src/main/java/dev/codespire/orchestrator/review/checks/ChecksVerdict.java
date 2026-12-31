package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.Checks;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.port.PullRequestLander.PullRequestPhase;
import dev.codespire.contract.port.PullRequestLander.ReviewChecks;
import dev.codespire.orchestrator.readmodel.CheckCounts;

import java.util.List;

/**
 * What one read of a waiting head's checks says (review waits for CI). The read is the land path's
 * ({@code GitHubCheckReduction}): commit statuses plus check runs, every run counted except a cancelled run that a
 * newer run of the same check replaced (for Actions, the same workflow and job name). The read holds the checks of the
 * repository's setting (V151): the required ones, or all of them; in both, a required check that has not reported is
 * pending, and named in {@code missing} ({@code PullRequestLander.readForReview}, artyomsv/code-spire#627).
 *
 * <ul>
 *   <li>{@link Kind#PENDING}: a check has not finished, or the pull request's head is no longer the waited one (the new
 *   head's own event replaces the wait).</li>
 *   <li>{@link Kind#NO_CHECKS}: the head has no status and no check run.</li>
 *   <li>{@link Kind#GREEN}: every check finished and passed.</li>
 *   <li>{@link Kind#RED}: every check finished and at least one did not pass ({@code failed} names them). A cancelled,
 *   timed-out or errored check is red too: only green starts a review.</li>
 *   <li>{@link Kind#UNREADABLE}: the forge could not be read ({@code reason} says why); the wait goes on until the
 *   timeout, and the operator is told at once.</li>
 * </ul>
 *
 * <p>{@code phase} is where the pull request is, from the same read: a skipped head is revived only on a green read of an
 * open pull request, and a wait on a merged or closed one ends with the review (artyomsv/code-spire#777), so a close
 * whose webhook was lost never starts a review.
 *
 * <p>{@code counts} says how far the checks are, for the Reviews list; null when this read cannot tell (no checks, a
 * list cut short, another head, or no answer). {@code missing} names the required checks that never reported, for the
 * timeout's notice; empty when every one did or the read cannot tell. {@code asked} is the repository's "Wait for" the
 * read was made in; an outcome is claimed only while the repository still has it (review of PR artyomsv/code-spire#630).
 * Null claims with no such guard.
 *
 * <p>{@code red} holds the checks behind {@code failed}, each with the handle on its own log: a check repair reads
 * exactly these and never looks one up by name. A {@code PENDING} verdict holds the ones that failed so far, which end
 * nothing by themselves: only a repair of a conflict reads them. {@code lasting} marks an answer that a later read repeats:
 * a read refused until a person changes the reviewer's access, or a check list longer than one read returns, which is
 * {@code PENDING} for the wait but not a check that still runs.
 *
 * <p>{@code merge} says whether the pull request conflicts with its base, from the same read; null while the forge has
 * not worked it out, for another head and for a read that failed. GitHub starts no {@code pull_request} workflow on a
 * conflicting pull request, which explains checks that never report (artyomsv/code-spire#664).
 */
public record ChecksVerdict(Kind kind, List<String> failed, String reason, PullRequestPhase phase,
                            CheckCounts counts, List<String> missing, CheckScope asked, List<FailedCheck> red,
                            boolean lasting, MergeState merge) {

    public enum Kind { PENDING, NO_CHECKS, GREEN, RED, UNREADABLE }

    public static final ChecksVerdict PENDING = new ChecksVerdict(Kind.PENDING, List.of());
    /** {@link #PENDING} for a check list that was cut short: a head's list only grows, so the next read is cut too. */
    private static final ChecksVerdict CUT_SHORT =
            new ChecksVerdict(Kind.PENDING, List.of(), null, PullRequestPhase.OPEN, null, List.of(), null, List.of(), true,
                    null);
    /** The land reader's mark for a check history it could not read in full (GitHubPullRequestLander). */
    static final String HISTORY_INCOMPLETE = "history_incomplete";

    public ChecksVerdict {
        failed = List.copyOf(failed);
        missing = List.copyOf(missing);
        red = List.copyOf(red);
    }

    public ChecksVerdict(Kind kind, List<String> failed) {
        this(kind, failed, null);
    }

    public ChecksVerdict(Kind kind, List<String> failed, String reason) {
        this(kind, failed, reason, PullRequestPhase.OPEN, null, List.of(), null, List.of(), false, null);
    }

    /** The same verdict of a pull request that is in {@code read}. */
    public ChecksVerdict in(PullRequestPhase read) {
        return new ChecksVerdict(kind, failed, reason, read, counts, missing, asked, red, lasting, merge);
    }

    /** Whether the pull request may still be reviewed; a read that did not ask or did not answer says true. */
    public boolean pullRequestOpen() {
        return phase == PullRequestPhase.OPEN;
    }

    /** The same verdict with how far the checks are. */
    public ChecksVerdict withCounts(CheckCounts known) {
        return new ChecksVerdict(kind, failed, reason, phase, known, missing, asked, red, lasting, merge);
    }

    /** The same verdict naming the required checks that have not reported. */
    public ChecksVerdict withMissing(List<String> names) {
        return new ChecksVerdict(kind, failed, reason, phase, counts, names, asked, red, lasting, merge);
    }

    /** The same verdict, read in the repository's {@code scope}. */
    public ChecksVerdict askedIn(CheckScope scope) {
        return new ChecksVerdict(kind, failed, reason, phase, counts, missing, scope, red, lasting, merge);
    }

    /** The same verdict with what the forge says of merging the pull request; null when that is not known. */
    public ChecksVerdict withMerge(MergeState state) {
        return new ChecksVerdict(kind, failed, reason, phase, counts, missing, asked, red, lasting, state);
    }

    private ChecksVerdict withRed(List<FailedCheck> soFar) {
        return new ChecksVerdict(kind, failed, reason, phase, counts, missing, asked, soFar, lasting, merge);
    }

    /** Whether the forge said that the pull request conflicts with its base; false while that is not known. */
    public boolean conflicting() {
        return merge != null && merge.conflicts();
    }

    /** A failed status may describe a problem introduced on the base even when Git merges cleanly. */
    public boolean needsBase() {
        return conflicting() || red.stream().anyMatch(FailedCheck::describedStatus);
    }

    /** A verdict that holds the review for {@code checks}. */
    private static ChecksVerdict red(List<FailedCheck> checks) {
        return new ChecksVerdict(Kind.RED, checks.stream().map(FailedCheck::name).toList(), null, PullRequestPhase.OPEN,
                null, List.of(), null, checks, false, null);
    }

    /** A read that failed, and why (an HTTP status when the forge gave one). */
    public static ChecksVerdict unreadable(String reason) {
        return new ChecksVerdict(Kind.UNREADABLE, List.of(), reason);
    }

    /** A read refused until a person changes the reviewer's access; asking again gives the same answer. */
    public static ChecksVerdict refused(String reason) {
        return new ChecksVerdict(Kind.UNREADABLE, List.of(), reason, PullRequestPhase.OPEN, null, List.of(), null,
                List.of(), true, null);
    }

    /** The verdict on {@code head} from a read of its pull request whose counted set is not known. */
    public static ChecksVerdict of(LandState pullRequest, String head) {
        return of(pullRequest, head, null);
    }

    /** The verdict on {@code head} from the review's read of its checks, which says the set it counted. */
    public static ChecksVerdict of(ReviewChecks read, String head) {
        ChecksVerdict verdict = of(read.pullRequest(), head, read.counted());
        // Another head's read says nothing about this one's missing checks.
        return head.equals(read.pullRequest().headSha()) ? verdict.withMissing(read.missing()) : verdict;
    }

    private static ChecksVerdict of(LandState pullRequest, String head, CheckScope counted) {
        ChecksVerdict verdict = ofChecks(pullRequest, head, counted);
        if (head.equals(pullRequest.headSha())) verdict = verdict.withMerge(MergeState.of(pullRequest));
        return verdict.in(PullRequestPhase.of(pullRequest.state(), pullRequest.merged()));
    }

    private static ChecksVerdict ofChecks(LandState pullRequest, String head, CheckScope counted) {
        CheckSummary checks = pullRequest.checks();
        if (!head.equals(pullRequest.headSha()) || checks == null) return PENDING;
        // Before the zero count: a list cut short that held nothing to count yet is not a head without checks.
        if (incomplete(checks)) return CUT_SHORT;
        if (checks.total() == 0) return new ChecksVerdict(Kind.NO_CHECKS, List.of());
        CheckCounts counts = new CheckCounts(checks.done(), checks.failed().size(), checks.total(), counted);
        if (checks.done() < checks.total()) return PENDING.withCounts(counts).withRed(checks.failed());
        if (checks.state() == Checks.PASSED) return new ChecksVerdict(Kind.GREEN, List.of()).withCounts(counts);
        return red(checks.failed()).withCounts(counts);
    }

    /** More checks than one read returns: nothing is known to have failed, so the wait goes on to its timeout. */
    private static boolean incomplete(CheckSummary checks) {
        return checks.failed().stream().anyMatch(check -> HISTORY_INCOMPLETE.equals(check.conclusion()));
    }
}
