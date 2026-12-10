package dev.codespire.orchestrator.repository;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MajorBlocksFromRoundTest {

    @Test
    void noValueIsRoundThree() {
        assertEquals(3, MajorBlocksFromRound.parse(null));
    }

    @Test
    void neverAndTwoToSixAreThemselves() {
        assertEquals(0, MajorBlocksFromRound.parse(0));
        assertEquals(2, MajorBlocksFromRound.parse(2));
        assertEquals(6, MajorBlocksFromRound.parse(6));
    }

    @Test
    void oneSevenAndANegativeAreRefusedWithTheValue() {
        for (int value : new int[] {1, 7, -1}) {
            IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                    () -> MajorBlocksFromRound.parse(value));
            assertTrue(refused.getMessage().endsWith("not " + value), refused.getMessage());
        }
    }

    @Test
    void minorIsRaisedToMajorAndTheOthersStay() {
        assertEquals(BlockApprovalAt.MAJOR, BlockApprovalAt.MINOR.raisedToMajor());
        assertEquals(BlockApprovalAt.MAJOR, BlockApprovalAt.MAJOR.raisedToMajor());
        assertEquals(BlockApprovalAt.BLOCKER, BlockApprovalAt.BLOCKER.raisedToMajor());
    }
}
