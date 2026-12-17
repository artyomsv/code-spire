package dev.codespire.orchestrator.readmodel;

import dev.codespire.contract.review.ReviewRound;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import dev.codespire.orchestrator.repository.BlockingRule;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The open findings that hold a pull request, with documents told apart by the stored place (severity ladder). */
class OpenFindingCountsDocumentsTest {

    private static int blocking(String loc, String slug, int round) {
        return OpenFindingCounts.of(Map.of("TEST-key", new OpenFindingCounts.Located(loc, slug)), 1)
                .blocking(BlockingRule.of(BlockApprovalAt.MINOR, Optional.of(new ReviewRound(round, 2, 4))));
    }

    @Test
    void aDocumentMajorDoesNotCountAndACodeMajorDoes() {
        assertEquals(0, blocking("docs/runbook.md:12", "warning", 1));
        assertEquals(1, blocking("docs/runbook.md:12", "critical", 5));
        assertEquals(1, blocking("src/A.java:12", "warning", 5));
    }

    @Test
    void thePlaceIsReadWholeWithAColonOrWithoutALine() {
        assertEquals(0, blocking("docs/a:b.md:12", "warning", 1));
        assertEquals(0, blocking("docs/runbook.md", "warning", 1));
        assertEquals(1, blocking(null, "warning", 1));
    }
}
