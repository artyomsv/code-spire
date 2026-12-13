package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.Checks;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.port.PullRequestLander.LandState;

import java.util.List;

/**
 * What one read of a waiting head's checks says (review waits for CI). The read is the land path's
 * ({@code GitHubCheckReduction}): commit statuses plus check runs, every run counted except a cancelled run that a
 * newer run of the same check replaced (for Actions, the same workflow and job name).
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
 * <p>{@code pullRequestOpen} is the forge's own answer from the same read: a skipped head is revived only on a green
 * read of an open pull request, so a close whose webhook was lost never starts a review.
 */
public record ChecksVerdict(Kind kind, List<String> failed, String reason, boolean pullRequestOpen) {

    public enum Kind { PENDING, NO_CHECKS, GREEN, RED, UNREADABLE }

    public static final ChecksVerdict PENDING = new ChecksVerdict(Kind.PENDING, List.of());
    /** The land reader's mark for a check history it could not read in full (GitHubPullRequestLander). */
    static final String HISTORY_INCOMPLETE = "history_incomplete";
    /** The forge's state of an open pull request. */
    private static final String OPEN = "open";

    public ChecksVerdict {
        failed = List.copyOf(failed);
    }

    public ChecksVerdict(Kind kind, List<String> failed) {
        this(kind, failed, null, true);
    }

    public ChecksVerdict(Kind kind, List<String> failed, String reason) {
        this(kind, failed, reason, true);
    }

    /** The same verdict read from a pull request that is closed or merged. */
    public ChecksVerdict closed() {
        return new ChecksVerdict(kind, failed, reason, false);
    }

    /** A read that failed, and why (an HTTP status when the forge gave one). */
    public static ChecksVerdict unreadable(String reason) {
        return new ChecksVerdict(Kind.UNREADABLE, List.of(), reason);
    }

    /** The verdict on {@code head} from a read of its pull request, over every check. */
    public static ChecksVerdict of(LandState pullRequest, String head) {
        return of(pullRequest, null, head);
    }

    /**
     * The verdict on {@code head} over the checks its target branch requires, when it requires any ({@code required}
     * non-null), else over every check: a check nobody requires, a stuck one included, never holds the review (the
     * review waits for required checks, 2026-12-13).
     */
    public static ChecksVerdict of(LandState pullRequest, CheckSummary required, String head) {
        ChecksVerdict verdict = ofChecks(pullRequest, required == null ? pullRequest.checks() : required, head);
        return OPEN.equalsIgnoreCase(pullRequest.state()) && !pullRequest.merged() ? verdict : verdict.closed();
    }

    private static ChecksVerdict ofChecks(LandState pullRequest, CheckSummary checks, String head) {
        if (!head.equals(pullRequest.headSha()) || checks == null) return PENDING;
        if (checks.total() == 0) return new ChecksVerdict(Kind.NO_CHECKS, List.of());
        if (checks.done() < checks.total() || incomplete(checks)) return PENDING;
        if (checks.state() == Checks.PASSED) return new ChecksVerdict(Kind.GREEN, List.of());
        return new ChecksVerdict(Kind.RED, checks.failed().stream().map(FailedCheck::name).toList());
    }

    /** More checks than one read returns: nothing is known to have failed, so the wait goes on to its timeout. */
    private static boolean incomplete(CheckSummary checks) {
        return checks.failed().stream().anyMatch(check -> HISTORY_INCOMPLETE.equals(check.conclusion()));
    }
}
