package dev.codespire.orchestrator.readmodel;

import dev.codespire.contract.review.DecidedFinding;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.Severity;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The closed findings a prior run carries to the next review (declined findings). */
class ReviewProjectionDecidedTest {

    private static ReviewProjection.ReconciliationEntry entry(String loc, String status, String threadRef) {
        return new ReviewProjection.ReconciliationEntry("warning", loc, "TEST-" + loc, status, "TEST-note " + loc,
                threadRef, null);
    }

    @Test
    void closedEntriesAreDecidedWithTheirNote() {
        List<DecidedFinding> decided = ReviewProjection.decidedOf(List.of(
                entry("src/A.java:4", "ACKNOWLEDGED", "t-1"),
                entry("src/B.java:9", "RESOLVED", "t-2"),
                entry("src/C.java:2", "SUPERSEDED", null)), List.of());

        assertEquals(List.of(
                new DecidedFinding("src/A.java", 4, Severity.MAJOR, "TEST-src/A.java:4",
                        FindingVerdict.Status.ACKNOWLEDGED, "TEST-note src/A.java:4"),
                new DecidedFinding("src/B.java", 9, Severity.MAJOR, "TEST-src/B.java:9",
                        FindingVerdict.Status.RESOLVED, "TEST-note src/B.java:9"),
                new DecidedFinding("src/C.java", 2, Severity.MAJOR, "TEST-src/C.java:2",
                        FindingVerdict.Status.SUPERSEDED, "TEST-note src/C.java:2")), decided);
    }

    @Test
    void openEntriesAreNotDecided() {
        assertEquals(List.of(), ReviewProjection.decidedOf(List.of(
                entry("src/A.java:4", "UNCHANGED", "t-1"),
                entry("src/B.java:9", "STILL_OPEN", "t-2")), List.of()));
    }

    /** A closed finding the open set holds again, by its thread or its place, is judged with the open ones. */
    @Test
    void aFindingOpenAgainIsNotDecided() {
        List<PriorFinding> open = List.of(
                new PriorFinding("src/A.java", 40, Severity.MAJOR, "TEST-moved", "t-1"),
                new PriorFinding("src/B.java", 9, Severity.MAJOR, "TEST-same place", null));

        assertEquals(List.of(), ReviewProjection.decidedOf(List.of(
                entry("src/A.java:4", "ACKNOWLEDGED", "t-1"),
                entry("src/B.java:9", "RESOLVED", "t-2")), open));
    }

    @Test
    void aMalformedEntryIsSkipped() {
        assertEquals(1, ReviewProjection.decidedOf(List.of(
                entry("no-line", "ACKNOWLEDGED", "t-1"),
                entry("src/B.java:9", "ACKNOWLEDGED", "t-2")), List.of()).size());
    }
}
