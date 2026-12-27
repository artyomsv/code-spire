package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.ChecksChanged;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.port.PullRequestLander;
import dev.codespire.orchestrator.readmodel.CheckCounts;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * How a wait for checks ends (docs/superpowers/specs/2026-11-24-review-waits-for-ci-design.md, Tests): a webhook or
 * the sweep reads the head, green starts the review, red skips it, the timeout starts one that never approves. These
 * run each resolution to completion; {@link ChecksWaitRaceTest} interleaves them.
 */
class ChecksWaitResolverTest extends ChecksWaitFixture {

    private void waiting() {
        requestRun(HEAD);
        statuses.clear();
        history.clear();
        historyDetails.clear();
    }

    private void wake(String head) {
        resolver().wake(REPOSITORY_ID, new ChecksChanged(REPO, head));
    }

    @Test
    void aWebhookWakeUpStartsTheReviewOnGreenWithoutTheSweep() {
        waiting();
        verdict = green();
        wake(HEAD);
        ActionCommand.FetchDiff started = fetches().getFirst();
        assertEquals(HEAD, started.commit());
        assertEquals("TEST-packed-at-start", started.scmCredential(), "the credential is packed when the review starts");
        assertTrue(started.untrustedPullRequest());
        assertEquals(List.of("reviewing"), statuses);
        assertEquals(ChecksWait.Stage.STARTED, waits.rowOf(REVIEW_ID).stage());
    }

    /** A refused read is recorded on the wait at once (the bell), and the next read that answers clears it. */
    @Test
    void anUnreadableReadIsRecordedAndClearedByTheNextAnswer() {
        waiting();
        verdict = ChecksVerdict.unreadable("HTTP 403");
        wake(HEAD);
        assertTrue(fetches().isEmpty(), "the wait goes on");
        verdict = ChecksVerdict.PENDING;
        wake(HEAD);
        assertEquals(java.util.Arrays.asList("HTTP 403", null), readFailures);
    }

    /** The list's badge: each read of a waiting head stores its counts, and a read that failed leaves the last ones. */
    @Test
    void aWaitStoresHowFarItsChecksAre() {
        waiting();
        verdict = ChecksVerdict.PENDING.withCounts(new CheckCounts(4, 1, 9));
        wake(HEAD);
        verdict = ChecksVerdict.unreadable("HTTP 502");
        wake(HEAD);
        verdict = ChecksVerdict.PENDING;
        wake(HEAD);
        assertEquals(List.of("waiting:4/1/9", "waiting:unknown"), counted);
    }

    @Test
    void aSkipStoresTheCountsOfTheReadThatSkippedIt() {
        waiting();
        verdict = red("TEST-build", "TEST-lint").withCounts(new CheckCounts(9, 2, 9));
        wake(HEAD);
        assertEquals(List.of("skipped:9/2/9"), counted);
    }

    @Test
    void theSweepStartsItWhenNoWebhookArrives() {
        waiting();
        verdict = green();
        sweep().sweep();
        assertEquals(1, fetches().size());
    }

    /** Sequential duplicates: a second wake-up after the first finished finds no wait to act on. */
    @Test
    void aRepeatedWakeUpStartsOneReview() {
        waiting();
        verdict = green();
        ChecksWait wait = waits.rowOf(REVIEW_ID);
        resolver().resolve(wait);
        resolver().resolve(wait);
        wake(HEAD);
        assertEquals(1, fetches().size());
    }

    @Test
    void aHeadWithNoChecksStartsAfterTheGraceRead() {
        verdict = new ChecksVerdict(ChecksVerdict.Kind.NO_CHECKS, List.of());
        waits.startWaiting(waitOn(HEAD, 5));
        resolver().resolve(waits.rowOf(REVIEW_ID));
        assertTrue(emitted.isEmpty(), "checks may still register within the grace period");
        // The same run read again once its grace has passed. Registering the run a second time would be refused: a
        // registration never replaces a row of the same or a later round, so the row keeps its own start.
        resolver().resolve(waitOn(HEAD, ChecksWaitDecision.GRACE.toSeconds()));
        assertEquals(1, fetches().size());
    }


    @Test
    void redSkipsTheReviewChargesNothingAndSendsNothing() {
        waiting();
        verdict = red("TEST-build", "TEST-lint");
        wake(HEAD);
        assertTrue(fetches().isEmpty(), "no review runs, so nothing is charged");
        assertEquals(new RecordCommand.SkipReview(HEAD, round(), ChecksWaitStatus.CHECKS_FAILED), recorded.getLast());
        assertEquals(ReviewState.Status.CANCELLED, state.status());
        assertTrue(emitted.isEmpty(), "Verdict labels off: no label command either");
        assertTrue(notes.getLast().contains("TEST-build, TEST-lint"), notes.toString());
        assertEquals(List.of("ChecksFailed"), history);
        assertEquals(ChecksWait.Stage.SKIPPED, waits.rowOf(REVIEW_ID).stage());
    }

    /** Verdict labels on: the skip asks the worker for review: ci-failed on the skipped head, for this run, once. */
    @Test
    void redWithVerdictLabelsOnSendsOneLabelCommandForItsRun() {
        verdictLabels = true;
        waiting();
        verdict = red("TEST-build");
        wake(HEAD);
        ActionCommand.LabelChecksFailed label = labels().getFirst();
        assertEquals(List.of(label), emitted, "only the label: no review runs");
        assertEquals(HEAD, label.commit());
        assertEquals(round(), label.round());
        assertEquals(7L, label.prId());
        assertEquals("TEST-packed-at-start", label.scmCredential());
        wake(HEAD);
        assertEquals(1, labels().size(), "a repeated wake-up finds no wait and sends nothing");
    }

    /** "Start review" changed to Immediately while the run waited: the skip stands, but no ci-failed label. */
    @Test
    void redAfterStartReviewTurnedImmediatelySendsNoLabel() {
        verdictLabels = true;
        waiting();
        setting = dev.codespire.orchestrator.repository.StartReview.IMMEDIATELY;
        verdict = red("TEST-build");
        wake(HEAD);
        assertEquals(ReviewState.Status.CANCELLED, state.status());
        assertTrue(emitted.isEmpty(), emitted.toString());
    }

    /** After a red skip, a new commit is a new run that waits for its own checks. */
    @Test
    void aNewCommitAfterRedWaitsAgain() {
        waiting();
        verdict = red("TEST-build");
        wake(HEAD);
        requestRun(NEXT_HEAD);
        assertEquals(NEXT_HEAD, waits.rowOf(REVIEW_ID).head());
        assertTrue(fetches().isEmpty());
    }

    /** A wake-up for the superseded head finds no wait on it; the new head still waits. */
    @Test
    void aSupersededHeadsWakeUpDoesNothing() {
        waiting();
        requestRun(NEXT_HEAD);
        verdict = green();
        wake(HEAD);
        assertTrue(emitted.isEmpty());
        assertTrue(reads.isEmpty(), "no read for a head nothing waits on");
        assertEquals(NEXT_HEAD, waits.rowOf(REVIEW_ID).head());
    }

    /** A closed pull request ends the wait: the aggregate cancelled the run, so the next read drops it unread. */
    @Test
    void aCloseEndsTheWait() {
        waiting();
        state = new ReviewState(REVIEW_ID, REPO, 7L, ReviewState.Status.CANCELLED, HEAD, Set.of(), null, Map.of(),
                Set.of());
        verdict = green();
        wake(HEAD);
        assertTrue(emitted.isEmpty());
        assertTrue(reads.isEmpty());
        assertFalse(waits.isWaiting(REVIEW_ID));
    }

    @Test
    void pendingChecksAtTheTimeoutStartAReviewThatMayNotApprove() {
        waits.startWaiting(waitOn(HEAD, ChecksWaitDecision.TIMEOUT.toSeconds()));
        resolver().resolve(waits.rowOf(REVIEW_ID));
        assertEquals(1, fetches().size());
        assertTrue(waits.startedUnfinished(new ChecksWait.Run(REVIEW_ID, HEAD, round())), "the kept row holds the verdict below Approve");
        assertEquals(List.of("reviewing"), statuses);
        assertEquals(List.of("ChecksTimedOut"), history);
    }

    /**
     * The decision on missing checks (artyomsv/code-spire#627): one passing required check and one that never reports
     * stay 1 of 2 and start nothing; at the timeout one review starts, which never approves, and its history line names
     * the head and each check that never reported, and never says the checks finished.
     */
    @Test
    void aRequiredCheckThatNeverReportsHoldsTheWaitToTheTimeoutAndIsNamed() {
        waiting();
        verdict = ChecksVerdict.PENDING.withCounts(new CheckCounts(1, 0, 2, PullRequestLander.CheckScope.REQUIRED))
                .withMissing(List.of("kubernetes arm, cilium"));
        wake(HEAD);
        assertTrue(fetches().isEmpty(), "no normal start while a required check has not reported");
        assertEquals(List.of("waiting:1/0/2 REQUIRED"), counted);
        resolver().resolve(waitOn(HEAD, ChecksWaitDecision.TIMEOUT.toSeconds()));
        resolver().resolve(waitOn(HEAD, ChecksWaitDecision.TIMEOUT.toSeconds()));
        assertEquals(1, fetches().size(), "one start, however many reads come at the timeout");
        assertTrue(waits.startedUnfinished(new ChecksWait.Run(REVIEW_ID, HEAD, round())), "it never approves");
        assertEquals(List.of("ChecksTimedOut"), history);
        String detail = historyDetails.getFirst();
        assertTrue(detail.contains(HEAD), detail);
        assertTrue(detail.contains("1 required check never reported: \"kubernetes arm, cilium\""), detail);
        assertFalse(detail.contains("finished"), detail);
    }

    /** A line break inside a name stays inside that name: one check is one check in the notice. */
    @Test
    void aNameWithALineBreakIsOneCheck() {
        waiting();
        verdict = ChecksVerdict.PENDING.withCounts(new CheckCounts(0, 0, 1, PullRequestLander.CheckScope.REQUIRED))
                .withMissing(List.of("integration\nwindows"));
        resolver().resolve(waitOn(HEAD, ChecksWaitDecision.TIMEOUT.toSeconds()));
        String detail = historyDetails.getFirst();
        assertTrue(detail.contains("1 required check never reported: \"integration windows\""), detail);
    }

    /** A late report that completes the checks starts the review as usual, with no note of a missing check. */
    @Test
    void aLateReportThatCompletesTheChecksStartsTheReview() {
        waiting();
        verdict = ChecksVerdict.PENDING.withCounts(new CheckCounts(1, 0, 2, PullRequestLander.CheckScope.REQUIRED))
                .withMissing(List.of("kubernetes arm"));
        wake(HEAD);
        verdict = green();
        wake(HEAD);
        assertEquals(1, fetches().size());
        assertEquals(List.of("ChecksPassed"), history);
    }

    /** A save of "Wait for" after the read and before the claim starts nothing; the next read, in the new set, does. */
    @Test
    void aSaveBetweenTheReadAndTheClaimStartsNothing() {
        waiting();
        verdict = green().askedIn(PullRequestLander.CheckScope.REQUIRED);
        waits.repositoryScope = PullRequestLander.CheckScope.ALL;
        wake(HEAD);
        assertTrue(fetches().isEmpty(), "a verdict of the old setting is not claimed");
        verdict = green().askedIn(PullRequestLander.CheckScope.ALL);
        wake(HEAD);
        assertEquals(1, fetches().size());
    }

    /** The close webhook was lost: green checks of a merged pull request start nothing, and the review ends. */
    @Test
    void aMergedPullRequestEndsTheReviewAndStartsNoRun() {
        waiting();
        verdict = green().in(PullRequestLander.PullRequestPhase.MERGED);
        wake(HEAD);
        assertTrue(emitted.isEmpty(), emitted.toString());
        assertEquals(new RecordCommand.SkipReview(HEAD, round(), "MERGED"), recorded.getLast());
        assertEquals(ReviewState.Status.CANCELLED, state.status());
        assertEquals("MERGED", prState);
        assertEquals(List.of("PullRequestClosed"), history);
        assertEquals(List.of("merged, found while the review waited for its checks"), historyDetails);
        assertNull(waits.rowOf(REVIEW_ID), "nothing waits any more");
    }

    /** Before the red rule: a closed pull request is not reported as skipped for its failed checks. */
    @Test
    void aClosedPullRequestWithRedChecksIsClosedAndNotSkipped() {
        waiting();
        verdict = red("TEST-build").in(PullRequestLander.PullRequestPhase.CLOSED);
        wake(HEAD);
        assertEquals("CLOSED", prState);
        assertEquals(List.of("PullRequestClosed"), history);
        assertTrue(counted.isEmpty(), counted.toString());
        assertNull(waits.rowOf(REVIEW_ID));
    }

    /** A failed read knows nothing of the pull request, whatever its fields say. */
    @Test
    void anUnreadableReadNeverEndsTheReview() {
        waiting();
        verdict = ChecksVerdict.unreadable("HTTP 502").in(PullRequestLander.PullRequestPhase.CLOSED);
        wake(HEAD);
        assertEquals("OPEN", prState);
        assertTrue(state.isReviewing());
        assertTrue(waits.isWaiting(REVIEW_ID));
    }

    @Test
    void anUnknownStateOfThePullRequestEndsNothing() {
        waiting();
        verdict = ChecksVerdict.PENDING.in(PullRequestLander.PullRequestPhase.UNKNOWN);
        wake(HEAD);
        assertEquals("OPEN", prState);
        assertTrue(waits.isWaiting(REVIEW_ID));
    }

    /** Reopened during the read: the old answer closes nothing and starts nothing, and the next read decides. */
    @Test
    void aPullRequestReportedDuringTheReadKeepsWaiting() {
        waiting();
        verdict = green().in(PullRequestLander.PullRequestPhase.CLOSED);
        duringRead = () -> closeReads.lastReport++;
        wake(HEAD);
        assertEquals("OPEN", prState);
        assertTrue(emitted.isEmpty());
        assertTrue(waits.isWaiting(REVIEW_ID));
        verdict = green();
        wake(HEAD);
        assertEquals(1, fetches().size());
    }

    @Test
    void pendingChecksBeforeTheTimeoutKeepWaiting() {
        waiting();
        wake(HEAD);
        assertTrue(emitted.isEmpty());
        assertTrue(waits.isWaiting(REVIEW_ID));
    }

    @Test
    void anEventForAHeadWithNoWaitingReviewDoesNothing() {
        wake(HEAD);
        resolver().wake(UUID.randomUUID(), new ChecksChanged(REPO, HEAD));
        assertTrue(emitted.isEmpty());
        assertTrue(reads.isEmpty());
    }
}
