package dev.codespire.orchestrator.readmodel;

import dev.codespire.contract.review.DecidedFinding;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.PriorFinding;
import dev.codespire.contract.review.Severity;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The declined findings a prior run carries to the next review. */
class DeclinedFindingsTest {

    private static final String REVIEW = "review::TEST-ws/TEST-repo#1";

    private static ReviewProjection.ReconciliationEntry entry(String loc, String status, String threadRef) {
        return new ReviewProjection.ReconciliationEntry("warning", loc, "TEST-" + loc, status, "TEST-note " + loc,
                threadRef, null);
    }

    @Test
    void aDeclineIsCarriedWithItsNote() {
        assertEquals(List.of(new DecidedFinding("t-1", "src/A.java", 4, Severity.MAJOR, "TEST-src/A.java:4",
                        FindingVerdict.Status.ACKNOWLEDGED, "TEST-note src/A.java:4", null)),
                DeclinedFindings.of(List.of(entry("src/A.java:4", "ACKNOWLEDGED", "t-1")), List.of(), REVIEW));
    }

    /** Round-aware re-review, slice 3: a declined entry carries how and who, so the next round matches it. */
    @Test
    void aDeclinedEntryCarriesHowAndWho() {
        ReviewProjection.ReconciliationEntry declined = new ReviewProjection.ReconciliationEntry("warning",
                "src/A.java:4", "TEST message", "ACKNOWLEDGED", "Withdrawn after a reply.", "t-1", null, "REPLY",
                "TEST-dev-id", "dev");

        assertEquals(new dev.codespire.contract.review.Decline(dev.codespire.contract.review.Decline.Source.REPLY,
                "TEST-dev-id", "dev"), DeclinedFindings.of(List.of(declined), List.of(), REVIEW).getFirst().decline());
    }

    /** Review of PR #533: a fixed or removed finding is not listed, so a later return of the problem is reported. */
    @Test
    void fixedRemovedAndOpenEntriesAreNotCarried() {
        assertEquals(List.of(), DeclinedFindings.of(List.of(
                entry("src/A.java:4", "RESOLVED", "t-1"),
                entry("src/B.java:9", "SUPERSEDED", "t-2"),
                entry("src/C.java:2", "UNCHANGED", "t-3"),
                entry("src/D.java:2", "STILL_OPEN", "t-4")), List.of(), REVIEW));
    }

    /** A decline the open set holds again, by its thread or its place, is judged with the open ones. */
    @Test
    void aFindingOpenAgainIsNotCarried() {
        List<PriorFinding> open = List.of(
                new PriorFinding("src/A.java", 40, Severity.MAJOR, "TEST-moved", "t-1"),
                new PriorFinding("src/B.java", 9, Severity.MAJOR, "TEST-same place", null));

        assertEquals(List.of(), DeclinedFindings.of(List.of(
                entry("src/A.java:4", "ACKNOWLEDGED", "t-1"),
                entry("src/B.java:9", "ACKNOWLEDGED", "t-2")), open, REVIEW));
    }

    /** Review of PR #533: a null element or a status missing from a stored row is skipped, never thrown. */
    @Test
    void aNullOrMalformedEntryIsSkipped() {
        List<ReviewProjection.ReconciliationEntry> entries = new ArrayList<>(Arrays.asList(null,
                entry("src/A.java:4", null, "t-1"), entry("no-line", "ACKNOWLEDGED", "t-2"),
                entry("src/B.java:9", "ACKNOWLEDGED", "t-3")));

        assertEquals(1, DeclinedFindings.of(entries, List.of(), REVIEW).size());
    }

    /** Review of PR #533: the newest declines are kept, oldest first, so a long-lived pull request's command fits. */
    @Test
    void onlyTheNewestDeclinesAreCarried() {
        List<ReviewProjection.ReconciliationEntry> entries = new ArrayList<>();
        for (int line = 1; line <= DeclinedFindings.MAX_FINDINGS + 5; line++) {
            entries.add(entry("src/A.java:" + line, "ACKNOWLEDGED", "t-" + line));
        }

        List<DecidedFinding> carried = DeclinedFindings.of(entries, List.of(), REVIEW);

        assertEquals(DeclinedFindings.MAX_FINDINGS, carried.size());
        assertEquals(6, carried.getFirst().line());
        assertEquals(DeclinedFindings.MAX_FINDINGS + 5, carried.getLast().line());
    }

    @Test
    void aLongNoteIsCut() {
        ReviewProjection.ReconciliationEntry longNote = new ReviewProjection.ReconciliationEntry("warning",
                "src/A.java:4", "TEST-msg", "ACKNOWLEDGED", "x".repeat(DeclinedFindings.MAX_TEXT + 50), "t-1", null);

        assertEquals(DeclinedFindings.MAX_TEXT + 1,
                DeclinedFindings.of(List.of(longNote), List.of(), REVIEW).getFirst().note().length());
    }
}
