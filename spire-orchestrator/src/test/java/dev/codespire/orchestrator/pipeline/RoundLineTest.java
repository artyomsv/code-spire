package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.review.ReviewRound;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** What a review says first (severity ladder, spec section 5). */
class RoundLineTest {

    private static final String PRIOR = "be8c7b471609f9320fb0e738aa108721a04e9298";

    private static RoundLine.Open open(BlockApprovalAt level, int belowLevel, int inDocuments) {
        return new RoundLine.Open(level, belowLevel, inDocuments);
    }

    private static String line(int round, RoundLine.Open open) {
        return RoundLine.of(new ReviewRound(round, 2, 4), null, open);
    }

    @Test
    void theFirstRoundSaysNothing() {
        assertNull(line(1, open(BlockApprovalAt.MINOR, 0, 0)));
    }

    @Test
    void theMajorThresholdCountsWhatNoLongerBlocks() {
        assertEquals("**Round 2.** From round 2 only findings at Major and above are posted and block this pull request."
                + "\n\n", line(2, open(BlockApprovalAt.MAJOR, 0, 0)));
        assertEquals("**Round 3.** From round 2 only findings at Major and above are posted and block this pull request; "
                + "2 open findings below Major do not.\n\n", line(3, open(BlockApprovalAt.MAJOR, 2, 0)));
    }

    @Test
    void theBlockerThresholdSaysThatAnOldMajorStillBlocks() {
        assertEquals("**Round 4.** From this round only a new Blocker is posted. An open Major from an earlier round still "
                + "blocks.\n\n", line(4, open(BlockApprovalAt.MAJOR, 0, 0)));
    }

    /** At "Block approval at: Blocker" no Major blocks in any round, so the line does not say one does. */
    @Test
    void aRepositoryAtBlockerIsToldOnlyWhatIsPosted() {
        assertEquals("**Round 4.** From this round only a new Blocker is posted.\n\n",
                line(4, open(BlockApprovalAt.BLOCKER, 0, 0)));
        assertEquals("**Round 2.** From round 2 only findings at Major and above are posted.\n\n",
                line(2, open(BlockApprovalAt.BLOCKER, 0, 0)));
    }

    @Test
    void documentFindingsThatDoNotBlockAreCounted() {
        assertEquals("**Round 1.** 1 open finding in a document does not block.\n\n",
                line(1, open(BlockApprovalAt.MINOR, 0, 1)));
        assertEquals("**Round 1.** 2 open findings in documents do not block.\n\n",
                line(1, open(BlockApprovalAt.MINOR, 0, 2)));
    }

    /** A round that could not be read is null: the line names the delta without a number. */
    @Test
    void anUnreadRoundWritesNoNumber() {
        assertEquals("Reviewed the changes since `be8c7b4`.\n\n",
                RoundLine.of(null, PRIOR, open(BlockApprovalAt.MINOR, 0, 0)));
        assertNull(RoundLine.of(null, null, open(BlockApprovalAt.MINOR, 0, 0)));
    }

    @Test
    void theDeltaComesFirst() {
        assertEquals("**Round 4.** Reviewed the changes since `be8c7b4`. From this round only a new Blocker is posted.\n\n",
                RoundLine.of(new ReviewRound(4, 2, 4), PRIOR, open(BlockApprovalAt.BLOCKER, 0, 0)));
    }
}
