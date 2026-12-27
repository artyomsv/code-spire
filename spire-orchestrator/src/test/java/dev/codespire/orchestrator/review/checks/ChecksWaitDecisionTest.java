package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.port.PullRequestLander.CheckSummary;
import dev.codespire.contract.port.PullRequestLander.Checks;
import dev.codespire.contract.port.PullRequestLander.FailedCheck;
import dev.codespire.contract.port.PullRequestLander.LandState;
import dev.codespire.contract.port.PullRequestLander.PullRequestPhase;
import dev.codespire.contract.port.PullRequestLander.ReviewChecks;
import dev.codespire.orchestrator.review.checks.ChecksWaitDecision.Action;
import dev.codespire.orchestrator.readmodel.CheckCounts;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** The pure rule of "Start review: after checks finish": the verdict a read gives, and what each verdict does. */
class ChecksWaitDecisionTest {

    static final String HEAD = "a".repeat(40);
    private static final Instant SINCE = Instant.parse("1970-01-01T00:00:00Z");
    private static final ChecksWait WAIT = new ChecksWait("TEST-review", UUID.randomUUID(), HEAD, 1, false, SINCE,
            ChecksWait.Stage.WAITING, null);

    @Test
    void greenStartsAndRedSkipsAtOnce() {
        assertEquals(Action.START, decide(checks(Checks.PASSED, 3, 3), SINCE));
        assertEquals(Action.SKIP, decide(checks(Checks.FAILED, 3, 3), SINCE));
    }

    /** Only green starts: a cancelled, timed-out or errored check is not a pass. */
    @Test
    void aCheckThatIsNotCodeIsRedToo() {
        assertEquals(Action.SKIP, decide(checks(Checks.NOT_CODE, 2, 2), SINCE));
    }

    /** The reduction ranks FAILED above PENDING; a failure among unfinished checks still waits for the rest. */
    @Test
    void aFailureWhileOtherChecksRunKeepsWaiting() {
        assertEquals(Action.KEEP_WAITING, decide(checks(Checks.FAILED, 2, 3), SINCE.plusSeconds(120)));
    }

    @Test
    void noChecksWaitsForTheGraceReadThenStarts() {
        assertEquals(Action.KEEP_WAITING, decide(checks(Checks.PASSED, 0, 0), SINCE.plusSeconds(59)));
        assertEquals(Action.START, decide(checks(Checks.PASSED, 0, 0), SINCE.plus(ChecksWaitDecision.GRACE)));
    }

    /**
     * A head with no check reported yet whose branch requires one is not a check-free head: the required check is
     * counted pending, so the grace read does not start the review (artyomsv/code-spire#627).
     */
    @Test
    void anEmptyRollupWithARequiredCheckWaitsPastTheGrace() {
        ReviewChecks read = new ReviewChecks(pullRequest(HEAD, new CheckSummary(Checks.PENDING, 0, 1, List.of())),
                CheckScope.REQUIRED, List.of("TEST-kubernetes arm"));
        ChecksVerdict verdict = ChecksVerdict.of(read, HEAD);
        assertEquals(ChecksVerdict.Kind.PENDING, verdict.kind());
        assertEquals(new CheckCounts(0, 0, 1, CheckScope.REQUIRED), verdict.counts());
        assertEquals(List.of("TEST-kubernetes arm"), verdict.missing());
        assertEquals(Action.KEEP_WAITING, ChecksWaitDecision.decide(WAIT, verdict, SINCE.plus(ChecksWaitDecision.GRACE)));
    }

    /** The counts name the set the read counted: the "All checks" fallback of a REQUIRED read included. */
    @Test
    void theCountsNameTheSetTheReadCounted() {
        ReviewChecks fallback = new ReviewChecks(pullRequest(HEAD, new CheckSummary(Checks.PENDING, 1, 3, List.of())),
                CheckScope.ALL, List.of());
        assertEquals(new CheckCounts(1, 0, 3, CheckScope.ALL), ChecksVerdict.of(fallback, HEAD).counts());
    }

    @Test
    void pendingChecksStartAnUnfinishedReviewOnlyAtTheTimeout() {
        assertEquals(Action.KEEP_WAITING, decide(checks(Checks.PENDING, 1, 2), SINCE.plusSeconds(3599)));
        assertEquals(Action.START_UNFINISHED, decide(checks(Checks.PENDING, 1, 2), SINCE.plus(ChecksWaitDecision.TIMEOUT)));
    }

    @Test
    void anUnreadableForgeWaitsToTheTimeoutAndNeverSkips() {
        assertEquals(Action.KEEP_WAITING, ChecksWaitDecision.decide(WAIT, ChecksVerdict.unreadable("TEST-HTTP-403"),
                SINCE));
        assertEquals(Action.START_UNFINISHED, ChecksWaitDecision.decide(WAIT, ChecksVerdict.unreadable("TEST-HTTP-403"),
                SINCE.plus(ChecksWaitDecision.TIMEOUT)));
    }

    /** A pull request whose head moved on is not this wait's head: the new head's event replaces the wait. */
    @Test
    void aMovedHeadIsPendingNotGreen() {
        LandState moved = pullRequest("b".repeat(40), new CheckSummary(Checks.PASSED, 1, 1, List.of()));
        assertEquals(ChecksVerdict.Kind.PENDING, ChecksVerdict.of(moved, HEAD).kind());
    }

    @Test
    void redNamesTheFailedChecks() {
        LandState red = pullRequest(HEAD, new CheckSummary(Checks.FAILED, 2, 2,
                List.of(new FailedCheck("TEST-build", "failure", "", "", List.of()))));
        assertEquals(List.of("TEST-build"), ChecksVerdict.of(red, HEAD).failed());
    }

    /** A history the reader could not read in full proves no failure, so it waits rather than skipping. */
    @Test
    void anIncompleteHistoryIsPending() {
        LandState incomplete = pullRequest(HEAD, new CheckSummary(Checks.NOT_CODE, 5, 5,
                List.of(new FailedCheck("check history", ChecksVerdict.HISTORY_INCOMPLETE, "", "", List.of()))));
        assertEquals(ChecksVerdict.Kind.PENDING, ChecksVerdict.of(incomplete, HEAD).kind());
        org.junit.jupiter.api.Assertions.assertTrue(ChecksVerdict.of(incomplete, HEAD).lasting());
        LandState running = pullRequest(HEAD, checks(Checks.PENDING, 1, 2));
        org.junit.jupiter.api.Assertions.assertFalse(ChecksVerdict.of(running, HEAD).lasting(), "a check that runs will end");
    }

    /** Counts only what one complete read of this head says; anything else is unknown, never zero. */
    @Test
    void aVerdictCountsItsChecksOnlyWhenItKnowsThem() {
        List<FailedCheck> oneFailed = List.of(new FailedCheck("TEST-build", "failure", "", "", List.of()));
        CheckSummary pending = new CheckSummary(Checks.FAILED, 4, 9, oneFailed);
        assertEquals(new CheckCounts(4, 1, 9), ChecksVerdict.of(pullRequest(HEAD, pending), HEAD).counts());
        CheckSummary red = new CheckSummary(Checks.FAILED, 9, 9, oneFailed);
        assertEquals(new CheckCounts(9, 1, 9), ChecksVerdict.of(pullRequest(HEAD, red), HEAD).counts());
        assertNull(ChecksVerdict.of(pullRequest("b".repeat(40), pending), HEAD).counts(), "another head");
        assertNull(ChecksVerdict.of(pullRequest(HEAD, checks(Checks.PASSED, 0, 0)), HEAD).counts(), "no checks");
        CheckSummary cutShort = new CheckSummary(Checks.NOT_CODE, 4, 9,
                List.of(new FailedCheck("check history", ChecksVerdict.HISTORY_INCOMPLETE, "", "", List.of())));
        assertNull(ChecksVerdict.of(pullRequest(HEAD, cutShort), HEAD).counts(), "a list cut short");
    }

    /** Every check of a head, done or not, with none named as failed. */
    private static CheckSummary checks(Checks state, int done, int total) {
        return new CheckSummary(state, done, total, List.of());
    }

    private static Action decide(CheckSummary checks, Instant now) {
        LandState read = pullRequest(HEAD, checks);
        return ChecksWaitDecision.decide(WAIT, ChecksVerdict.of(read, HEAD), now);
    }

    /** The forge's own state rides on the verdict: only an open, unmerged pull request may revive a skip. */
    @Test
    void aClosedOrMergedPullRequestsVerdictSaysSo() {
        CheckSummary passed = new CheckSummary(Checks.PASSED, 1, 1, List.of());
        org.junit.jupiter.api.Assertions.assertTrue(ChecksVerdict.of(pullRequest(HEAD, passed), HEAD).pullRequestOpen());
        LandState closed = new LandState("closed", false, null, null, HEAD, "TEST-feature", "main", "c".repeat(40),
                null, null, passed);
        org.junit.jupiter.api.Assertions.assertFalse(ChecksVerdict.of(closed, HEAD).pullRequestOpen());
        assertEquals(PullRequestPhase.CLOSED, ChecksVerdict.of(closed, HEAD).phase());
        LandState merged = new LandState("open", true, null, null, HEAD, "TEST-feature", "main", "c".repeat(40),
                null, null, passed);
        org.junit.jupiter.api.Assertions.assertFalse(ChecksVerdict.of(merged, HEAD).pullRequestOpen());
        assertEquals(PullRequestPhase.MERGED, ChecksVerdict.of(merged, HEAD).phase());
        org.junit.jupiter.api.Assertions.assertEquals(ChecksVerdict.Kind.GREEN, ChecksVerdict.of(closed, HEAD).kind());
    }

    static LandState pullRequest(String head, CheckSummary checks) {
        return new LandState("open", false, null, null, head, "TEST-feature", "main", "c".repeat(40), null, null,
                checks);
    }
}
