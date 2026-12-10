package dev.codespire.orchestrator.review.checks;

import dev.codespire.orchestrator.repository.StartReview;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * A process that dies after the aggregate accepted a revival's round, before the round's wait or start was recorded,
 * leaves the row {@code reviving}; the sweep finishes it. Without that intent the review would read "reviewing" with
 * nothing to wait on and nothing sent.
 */
class SkippedRunRevivalRecoveryTest extends SkippedRunFixture {

    @Test
    void aRevivalWhoseWaitWasNotRecordedIsRecordedByTheSweep() {
        ChecksWait skip = skipped();
        verdict = green();
        waits.registerFailure = new IllegalStateException("TEST-database-lost");
        assertThrows(IllegalStateException.class, () -> wake(HEAD));
        assertEquals(skip.round() + 1, round(), "the aggregate accepted the round");
        assertEquals(ChecksWait.Stage.REVIVING, stage(), "the intent survives the failure");
        verdict = ChecksVerdict.PENDING;
        sweep().sweep();
        ChecksWait recovered = waits.rowOf(REVIEW_ID);
        assertEquals(ChecksWait.Stage.WAITING, recovered.stage());
        assertEquals(skip.round() + 1, recovered.round());
        assertEquals(2, revivals().size(), "the sweep asks again and is declined: the first made the round");
        assertEquals(skip.round() + 1, round(), "no second round");
        verdict = green();
        wake(HEAD);
        assertEquals(1, fetches().size(), "the recovered round starts on its green read");
    }

    @Test
    void aRevivalWhoseStartWasNotSentIsSentByTheSweep() {
        ChecksWait skip = skipped();
        setting = StartReview.IMMEDIATELY;
        verdict = green();
        duringSend = () -> {
            throw new IllegalStateException("TEST-broker-lost");
        };
        assertThrows(IllegalStateException.class, () -> wake(HEAD));
        assertEquals(ChecksWait.Stage.REVIVING, stage());
        sweep().sweep();
        assertEquals(1, fetches().size());
        assertEquals(skip.round() + 1, round(), "no second round");
        assertEquals(ChecksWait.Stage.REVIVED, stage());
        sweep().sweep();
        assertEquals(1, fetches().size(), "a finished revival is not sent again");
    }

    /** A review that moved on while the revival was unfinished: the sweep puts the row back to skipped. */
    @Test
    void anUnfinishedRevivalOfAReviewThatMovedOnIsRestored() {
        ChecksWait skip = skipped();
        rechecks.claimRevival(skip);
        state = reviewing(NEXT_HEAD, skip.round() + 1);
        sweep().sweep();
        assertEquals(ChecksWait.Stage.SKIPPED, stage());
        assertEquals(0, revivals().size());
    }
}
