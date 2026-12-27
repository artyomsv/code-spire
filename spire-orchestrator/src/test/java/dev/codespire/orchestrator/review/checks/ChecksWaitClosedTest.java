package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.ChecksChanged;
import dev.codespire.contract.port.PullRequestLander.PullRequestPhase;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A wait whose pull request ended while its close webhook was lost (artyomsv/code-spire#777): the wait sends the close
 * and starts nothing. The close itself ends the round, on the review's ordered consumer.
 */
class ChecksWaitClosedTest extends ChecksWaitFixture {

    private static final String MERGED = "1:MERGED:found while the review waited for its checks";
    private static final long TWO_HOURS = 7_200;

    private void waiting() {
        requestRun(HEAD);
        statuses.clear();
        history.clear();
    }

    private void wake() {
        resolver().wake(REPOSITORY_ID, new ChecksChanged(REPO, HEAD));
    }

    @Test
    void aMergedPullRequestSendsItsCloseAndStartsNoRun() {
        waiting();
        verdict = green().in(PullRequestPhase.MERGED);
        wake();
        assertEquals(List.of(MERGED), sentCloses);
        assertTrue(emitted.isEmpty(), emitted.toString());
        assertTrue(state.isReviewing(), "the event ends the round, not the read");
        assertTrue(waits.isWaiting(REVIEW_ID));
    }

    /** A lost event: the next read sends the close again. */
    @Test
    void theNextReadSendsTheCloseAgain() {
        waiting();
        verdict = green().in(PullRequestPhase.MERGED);
        wake();
        wake();
        assertEquals(List.of(MERGED, MERGED), sentCloses);
    }

    @Test
    void theWaitIsDroppedOnceTheCloseEndedTheRound() {
        waiting();
        verdict = green().in(PullRequestPhase.MERGED);
        wake();
        gate().lifecycle.handle(REVIEW_ID, new RecordCommand.CancelReview("MERGED"));
        reads.clear();
        wake();
        assertNull(waits.rowOf(REVIEW_ID));
        assertTrue(reads.isEmpty(), "a round that ended is not read");
    }

    /** Before the red rule: a closed pull request is not reported as skipped for its failed checks. */
    @Test
    void aClosedPullRequestWithRedChecksIsNotSkipped() {
        waiting();
        verdict = red("TEST-build").in(PullRequestPhase.CLOSED);
        wake();
        assertEquals(List.of("1:DECLINED:found while the review waited for its checks"), sentCloses);
        assertEquals(0, skips());
        assertTrue(counted.isEmpty(), counted.toString());
    }

    /** What the close is compared with is the report from before the forge was asked. */
    @Test
    void theCloseCarriesTheReportFromBeforeTheRead() {
        waiting();
        verdict = green().in(PullRequestPhase.MERGED);
        duringRead = () -> lastReport = 9;
        wake();
        assertEquals(List.of(MERGED), sentCloses);
    }

    /** A failed read knows nothing of the pull request, whatever its fields say. */
    @Test
    void anUnreadableReadSendsNothing() {
        waiting();
        verdict = ChecksVerdict.unreadable("HTTP 502").in(PullRequestPhase.CLOSED);
        wake();
        assertTrue(sentCloses.isEmpty(), sentCloses.toString());
        assertTrue(waits.isWaiting(REVIEW_ID));
    }

    @Test
    void anUnknownStateOfThePullRequestSendsNothing() {
        waiting();
        verdict = ChecksVerdict.PENDING.in(PullRequestPhase.UNKNOWN);
        wake();
        assertTrue(sentCloses.isEmpty(), sentCloses.toString());
        assertTrue(waits.isWaiting(REVIEW_ID));
    }

    /**
     * The timeout starts a review on a read that knows nothing. Not here: an earlier read, of another orchestrator, said
     * that the pull request ended. Each read has its own resolver.
     */
    @Test
    void theTimeoutStartsNoWaitWhosePullRequestEnded() {
        ChecksWait wait = longWait();
        verdict = green().in(PullRequestPhase.MERGED);
        resolver().resolve(wait);
        for (ChecksVerdict unknown : List.of(ChecksVerdict.unreadable("HTTP 502"), ChecksVerdict.refused("HTTP 403"),
                ChecksVerdict.PENDING.in(PullRequestPhase.UNKNOWN), ChecksVerdict.unreadable("HTTP 502"))) {
            verdict = unknown;
            resolver().resolve(wait);
            assertStillWaiting(unknown);
        }
    }

    /** An open answer whose read began first and ends last, for each kind of start. */
    @Test
    void anOlderOpenAnswerStartsNothing() {
        ChecksWait wait = longWait();
        for (ChecksVerdict open : List.of(green(), new ChecksVerdict(ChecksVerdict.Kind.NO_CHECKS, List.of()),
                ChecksVerdict.PENDING)) {
            duringRead = () -> {
                verdict = green().in(PullRequestPhase.MERGED);
                resolver().resolve(wait);
                verdict = open;
            };
            resolver().resolve(wait);
            assertStillWaiting(open);
        }
        assertEquals(List.of(MERGED, MERGED, MERGED), sentCloses);
    }

    /** The drop of an earlier round's wait, read before the new round began, leaves the new round's mark. */
    @Test
    void theDropOfAnEarlierRoundKeepsTheMark() {
        waiting();
        ChecksWait earlier = waits.rowOf(REVIEW_ID);
        requestRun(HEAD);
        verdict = green().in(PullRequestPhase.MERGED);
        wake();
        resolver().resolve(earlier);
        waits.age(REVIEW_ID, Duration.ofSeconds(TWO_HOURS));
        verdict = ChecksVerdict.unreadable("HTTP 502");
        wake();
        assertStillWaiting(verdict);
    }

    private void assertStillWaiting(ChecksVerdict read) {
        assertTrue(emitted.isEmpty(), read + ": " + emitted);
        assertTrue(waits.isWaiting(REVIEW_ID), read.toString());
    }

    /** The control: reopened, so the timeout starts it as before. */
    @Test
    void aReopenedPullRequestStartsOnTheTimeout() {
        ChecksWait wait = longWait();
        verdict = green().in(PullRequestPhase.MERGED);
        resolver().resolve(wait);
        verdict = ChecksVerdict.PENDING;
        resolver().resolve(wait);
        assertEquals(1, fetches().size());
    }

    private ChecksWait longWait() {
        waits.startWaiting(waitOn(HEAD, TWO_HOURS));
        return waits.rowOf(REVIEW_ID);
    }
}
