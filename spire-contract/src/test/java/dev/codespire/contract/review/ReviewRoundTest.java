package dev.codespire.contract.review;

import dev.codespire.contract.review.ReviewRound.Mode;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ReviewRoundTest {

    @Test
    void roundOneIsFull() {
        assertEquals(Mode.FULL, new ReviewRound(1, 3, ReviewRound.NO_LIMIT).mode());
    }

    @Test
    void roundTwoIsDeltaAtThree() {
        assertEquals(Mode.DELTA, new ReviewRound(2, 3, ReviewRound.NO_LIMIT).mode());
        assertFalse(new ReviewRound(2, 3, ReviewRound.NO_LIMIT).majorBlocks());
    }

    @Test
    void theThresholdRoundBlocksAtMajor() {
        assertEquals(Mode.MAJOR_BLOCKS, new ReviewRound(3, 3, ReviewRound.NO_LIMIT).mode());
        assertTrue(new ReviewRound(3, 3, ReviewRound.NO_LIMIT).majorBlocks());
    }

    @Test
    void neverKeepsDelta() {
        assertEquals(Mode.DELTA, new ReviewRound(40, ReviewRound.NEVER, ReviewRound.NO_LIMIT).mode());
    }

    @Test
    void thresholdTwoHasNoDeltaRound() {
        assertEquals(Mode.MAJOR_BLOCKS, new ReviewRound(2, 2, ReviewRound.NO_LIMIT).mode());
    }

    @Test
    void roundOneIsFullEvenAtThresholdTwo() {
        assertEquals(Mode.FULL, new ReviewRound(1, 2, ReviewRound.NO_LIMIT).mode());
    }

    @Test
    void refusesRoundZeroAndThresholdsOneAndSeven() {
        assertThrows(IllegalArgumentException.class, () -> new ReviewRound(0, 3, ReviewRound.NO_LIMIT));
        assertThrows(IllegalArgumentException.class, () -> new ReviewRound(2, 1, ReviewRound.NO_LIMIT));
        assertThrows(IllegalArgumentException.class, () -> new ReviewRound(2, 7, ReviewRound.NO_LIMIT));
    }

    @Test
    void theLimitRoundIsLimitAndOnlyMajorBlocks() {
        ReviewRound round = new ReviewRound(8, 3, 8);
        assertEquals(Mode.LIMIT, round.mode());
        assertTrue(round.majorBlocks());
        assertTrue(round.atLimit());
    }

    @Test
    void theRoundBeforeTheLimitIsNotAtIt() {
        ReviewRound round = new ReviewRound(7, 3, 8);
        assertEquals(Mode.MAJOR_BLOCKS, round.mode());
        assertFalse(round.atLimit());
    }

    @Test
    void noLimitNeverReachesLimit() {
        assertEquals(Mode.MAJOR_BLOCKS, new ReviewRound(40, 3, ReviewRound.NO_LIMIT).mode());
    }

    @Test
    void theLimitAppliesWhenTheThresholdIsNever() {
        assertEquals(Mode.LIMIT, new ReviewRound(8, ReviewRound.NEVER, 8).mode());
        assertTrue(new ReviewRound(8, ReviewRound.NEVER, 8).majorBlocks());
    }

    @Test
    void roundOneIsFullEvenAtALimitOfTwo() {
        assertEquals(Mode.FULL, new ReviewRound(1, 3, 2).mode());
        assertEquals(Mode.LIMIT, new ReviewRound(2, 3, 2).mode());
    }

    @Test
    void aLimitOutsideTheRangeIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new ReviewRound(2, 3, 1));
        assertThrows(IllegalArgumentException.class, () -> new ReviewRound(2, 3, 21));
        assertFalse(ReviewRound.isLimit(1));
        assertTrue(ReviewRound.isLimit(ReviewRound.NO_LIMIT));
        assertTrue(ReviewRound.isLimit(20));
    }

    @Test
    void aRoundWithoutALimitReadsAsNoLimit() throws Exception { // an older orchestrator's JSON
        ReviewRound round = new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue("{\"number\":4,\"majorBlocksFrom\":3}", ReviewRound.class);
        assertEquals(ReviewRound.NO_LIMIT, round.roundLimit());
        assertEquals(Mode.MAJOR_BLOCKS, round.mode());
    }

    @Test
    void onlyTheTwoResetTriggersResetRounds() {
        assertTrue(dev.codespire.contract.command.RecordCommand.RequestReview.resetsRounds("rerun_full"));
        assertTrue(dev.codespire.contract.command.RecordCommand.RequestReview.resetsRounds("retarget"));
        assertFalse(dev.codespire.contract.command.RecordCommand.RequestReview.resetsRounds("rerun"));
        assertFalse(dev.codespire.contract.command.RecordCommand.RequestReview.resetsRounds("UPDATED"));
        assertFalse(dev.codespire.contract.command.RecordCommand.RequestReview.resetsRounds(null));
    }
}
