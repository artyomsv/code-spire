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
        assertEquals(Mode.FULL, new ReviewRound(1, 3).mode());
    }

    @Test
    void roundTwoIsDeltaAtThree() {
        assertEquals(Mode.DELTA, new ReviewRound(2, 3).mode());
        assertFalse(new ReviewRound(2, 3).majorBlocks());
    }

    @Test
    void theThresholdRoundBlocksAtMajor() {
        assertEquals(Mode.MAJOR_BLOCKS, new ReviewRound(3, 3).mode());
        assertTrue(new ReviewRound(3, 3).majorBlocks());
    }

    @Test
    void neverKeepsDelta() {
        assertEquals(Mode.DELTA, new ReviewRound(40, ReviewRound.NEVER).mode());
    }

    @Test
    void thresholdTwoHasNoDeltaRound() {
        assertEquals(Mode.MAJOR_BLOCKS, new ReviewRound(2, 2).mode());
    }

    @Test
    void roundOneIsFullEvenAtThresholdTwo() {
        assertEquals(Mode.FULL, new ReviewRound(1, 2).mode());
    }

    @Test
    void refusesRoundZeroAndThresholdsOneAndSeven() {
        assertThrows(IllegalArgumentException.class, () -> new ReviewRound(0, 3));
        assertThrows(IllegalArgumentException.class, () -> new ReviewRound(2, 1));
        assertThrows(IllegalArgumentException.class, () -> new ReviewRound(2, 7));
    }
}
