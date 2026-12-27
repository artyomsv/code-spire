package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.ChecksChanged;
import dev.codespire.contract.port.PullRequestLander.PullRequestPhase;
import org.junit.jupiter.api.Test;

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

    /** The timeout starts a review on a read that failed. Not here: an earlier read said that the pull request ended. */
    @Test
    void theTimeoutStartsNoWaitWhosePullRequestEnded() {
        ChecksWaitResolver resolver = resolver();
        ChecksWait wait = longWait();
        verdict = green().in(PullRequestPhase.MERGED);
        resolver.resolve(wait);
        verdict = ChecksVerdict.unreadable("HTTP 502");
        resolver.resolve(wait);
        assertTrue(emitted.isEmpty(), emitted.toString());
        assertTrue(waits.isWaiting(REVIEW_ID));
    }

    /** The control: reopened, so the timeout starts it as before. */
    @Test
    void aReopenedPullRequestStartsOnTheTimeout() {
        ChecksWaitResolver resolver = resolver();
        ChecksWait wait = longWait();
        verdict = green().in(PullRequestPhase.MERGED);
        resolver.resolve(wait);
        verdict = ChecksVerdict.PENDING;
        resolver.resolve(wait);
        assertEquals(1, fetches().size());
    }

    private ChecksWait longWait() {
        waits.startWaiting(waitOn(HEAD, TWO_HOURS));
        return waits.rowOf(REVIEW_ID);
    }
}
