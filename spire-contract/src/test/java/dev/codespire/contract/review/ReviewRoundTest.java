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
        assertEquals(Mode.FULL, new ReviewRound(1, 3, ReviewRound.NEVER).mode());
    }

    @Test
    void roundTwoIsDeltaAtThree() {
        assertEquals(Mode.DELTA, new ReviewRound(2, 3, ReviewRound.NEVER).mode());
        assertFalse(new ReviewRound(2, 3, ReviewRound.NEVER).majorBlocks());
    }

    @Test
    void theThresholdRoundBlocksAtMajor() {
        assertEquals(Mode.MAJOR_BLOCKS, new ReviewRound(3, 3, ReviewRound.NEVER).mode());
        assertTrue(new ReviewRound(3, 3, ReviewRound.NEVER).majorBlocks());
    }

    @Test
    void neverKeepsDelta() {
        assertEquals(Mode.DELTA, new ReviewRound(40, ReviewRound.NEVER, ReviewRound.NEVER).mode());
    }

    @Test
    void thresholdTwoHasNoDeltaRound() {
        assertEquals(Mode.MAJOR_BLOCKS, new ReviewRound(2, 2, ReviewRound.NEVER).mode());
    }

    @Test
    void roundOneIsFullEvenAtThresholdTwo() {
        assertEquals(Mode.FULL, new ReviewRound(1, 2, ReviewRound.NEVER).mode());
    }

    @Test
    void refusesRoundZeroAndThresholdsOneAndSeven() {
        assertThrows(IllegalArgumentException.class, () -> new ReviewRound(0, 3, ReviewRound.NEVER));
        assertThrows(IllegalArgumentException.class, () -> new ReviewRound(2, 1, ReviewRound.NEVER));
        assertThrows(IllegalArgumentException.class, () -> new ReviewRound(2, 7, ReviewRound.NEVER));
    }

    @Test
    void fromTheBlockerThresholdOnlyBlockersArePostedAndMajorStillCounts() {
        ReviewRound round = new ReviewRound(8, 3, 8);
        assertEquals(Mode.BLOCKERS_ONLY, round.mode());
        assertTrue(round.majorBlocks());
        assertTrue(round.blockersOnly());
    }

    @Test
    void theRoundBeforeTheBlockerThresholdIsNotAtIt() {
        ReviewRound round = new ReviewRound(7, 3, 8);
        assertEquals(Mode.MAJOR_BLOCKS, round.mode());
        assertFalse(round.blockersOnly());
    }

    @Test
    void withoutABlockerThresholdTheModeStaysMajor() {
        assertEquals(Mode.MAJOR_BLOCKS, new ReviewRound(40, 3, ReviewRound.NEVER).mode());
    }

    @Test
    void theBlockerThresholdAppliesWhenTheMajorOneIsNever() {
        assertEquals(Mode.BLOCKERS_ONLY, new ReviewRound(8, ReviewRound.NEVER, 8).mode());
        assertTrue(new ReviewRound(8, ReviewRound.NEVER, 8).majorBlocks());
    }

    @Test
    void roundOneIsFullEvenAtABlockerThresholdOfTwo() {
        assertEquals(Mode.FULL, new ReviewRound(1, 3, 2).mode());
        assertEquals(Mode.BLOCKERS_ONLY, new ReviewRound(2, 3, 2).mode());
    }

    @Test
    void aBlockerThresholdOutsideTheRangeIsRefused() {
        assertThrows(IllegalArgumentException.class, () -> new ReviewRound(2, 3, 1));
        assertThrows(IllegalArgumentException.class, () -> new ReviewRound(2, 3, 21));
        assertFalse(ReviewRound.isBlockersFrom(1));
        assertTrue(ReviewRound.isBlockersFrom(ReviewRound.NEVER));
        assertTrue(ReviewRound.isBlockersFrom(20));
    }

    @Test
    void aRoundWithoutABlockerThresholdReadsAsNever() throws Exception { // an older orchestrator's JSON
        ReviewRound round = new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue("{\"number\":4,\"majorBlocksFrom\":3}", ReviewRound.class);
        assertEquals(ReviewRound.NEVER, round.blockersFrom());
        assertEquals(Mode.MAJOR_BLOCKS, round.mode());
    }

    @Test
    void theDefaultLadder() {
        assertEquals(java.util.List.of(Mode.FULL, Mode.MAJOR_BLOCKS, Mode.MAJOR_BLOCKS, Mode.BLOCKERS_ONLY),
                java.util.stream.IntStream.rangeClosed(1, 4)
                        .mapToObj(n -> new ReviewRound(n, 2, ReviewRound.DEFAULT_BLOCKERS_FROM).mode()).toList());
    }

    /** The worker is rolled first, so it reads commands that still name the app-wide round limit. */
    @Test
    void aCommandFromAnOlderOrchestratorReadsItsRoundLimit() throws Exception {
        ReviewRound round = new com.fasterxml.jackson.databind.ObjectMapper()
                .readValue("{\"number\":8,\"majorBlocksFrom\":3,\"roundLimit\":8}", ReviewRound.class);
        assertEquals(8, round.blockersFrom());
        assertFalse(round.documentsBlock());
        assertEquals(Mode.BLOCKERS_ONLY, round.mode());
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
