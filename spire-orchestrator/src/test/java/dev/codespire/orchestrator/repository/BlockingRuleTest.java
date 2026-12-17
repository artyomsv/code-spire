package dev.codespire.orchestrator.repository;

import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.Severity;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which open findings hold a pull request (severity ladder, spec sections 1 and 2). */
class BlockingRuleTest {

    private static BlockingRule rule(BlockApprovalAt level, int round) {
        return BlockingRule.of(level, Optional.of(new ReviewRound(round, 2, 4)));
    }

    /** An open Major from an earlier round still blocks at the Blocker threshold: the level stops at Major. */
    @Test
    void theLevelIsRaisedToMajorAndNoFurther() {
        assertEquals(BlockApprovalAt.MINOR, rule(BlockApprovalAt.MINOR, 1).level());
        assertEquals(BlockApprovalAt.MAJOR, rule(BlockApprovalAt.MINOR, 2).level());
        assertEquals(BlockApprovalAt.MAJOR, rule(BlockApprovalAt.MINOR, 9).level());
        assertTrue(rule(BlockApprovalAt.MINOR, 9).blocks("src/A.java", Severity.MAJOR));
    }

    @Test
    void theLadderNeverLowersARepositorysLevel() {
        assertEquals(BlockApprovalAt.BLOCKER, rule(BlockApprovalAt.BLOCKER, 9).level());
    }

    @Test
    void aDocumentBlocksOnlyAsABlocker() {
        BlockingRule first = rule(BlockApprovalAt.MINOR, 1);

        assertFalse(first.blocks("docs/runbook.md", Severity.MAJOR));
        assertTrue(first.blocks("docs/runbook.md", Severity.BLOCKER));
        assertTrue(first.blocks("CLAUDE.md", Severity.MAJOR));
        assertTrue(first.blocks(null, Severity.MAJOR), "a finding with no path is not in a document");
    }

    @Test
    void aDocumentBlocksWhereTheRepositorySaysSo() {
        assertTrue(BlockingRule.of(BlockApprovalAt.MAJOR, Optional.of(new ReviewRound(1, 2, 4, true)))
                .blocks("docs/runbook.md", Severity.MAJOR));
    }

    /** A round that cannot be read keeps the rule from before the ladder, the stricter one. */
    @Test
    void noRoundIsTheRepositorysLevelWithDocuments() {
        BlockingRule unread = BlockingRule.of(BlockApprovalAt.MINOR, Optional.empty());

        assertEquals(BlockingRule.at(BlockApprovalAt.MINOR), unread);
        assertTrue(unread.blocks("docs/runbook.md", Severity.MINOR));
    }
}
