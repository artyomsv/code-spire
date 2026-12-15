package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.Severity;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The re-review scope bound per round (round-aware re-review, spec §3): from the threshold, a Blocker only off the delta. */
class NewFindingScopeRoundTest {

    private static final String PRIOR = "1111111111111111111111111111111111111111";
    private static final ReviewRound LATE = new ReviewRound(4, 3, ReviewRound.NO_LIMIT);
    private static final ReviewRound EARLY = new ReviewRound(2, 3, ReviewRound.NO_LIMIT);
    private static final InterHeadDiff CHANGED = new InterHeadDiff.Changed(PRIOR, Map.of("a.java", Set.of(10)));

    private static Finding finding(int line, Severity severity) {
        return new Finding("a.java", new LineRange(line, line), severity, "TEST message", null);
    }

    private static ReviewResult result(Finding... findings) {
        return new ReviewResult(List.of(findings), "TEST summary", ModelUsage.of("m", 1, 1));
    }

    private static List<Severity> severities(ReviewResult result) {
        return result.findings().stream().map(Finding::severity).toList();
    }

    @Test
    void aMajorOffTheDeltaIsListedInALateRound() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(50, Severity.MAJOR)), CHANGED, LATE);

        assertTrue(bounded.findings().isEmpty());
        assertTrue(DroppedFindingsNote.summaryAndList(bounded).contains("`a.java:50` (Major)"));
        assertTrue(bounded.summary().contains("1 new finding was not posted"), bounded.summary());
        assertTrue(bounded.summary().contains("From round 3 a new finding off the changed lines is posted only when it "
                + "is a Blocker."), bounded.summary());
    }

    @Test
    void aMajorOffTheDeltaIsPostedInAnEarlyRound() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(50, Severity.MAJOR)), CHANGED, EARLY);

        assertEquals(List.of(Severity.MAJOR), severities(bounded));
        assertEquals("TEST summary", bounded.summary());
    }

    @Test
    void aBlockerOffTheDeltaIsAlwaysPosted() {
        assertEquals(List.of(Severity.BLOCKER),
                severities(NewFindingScope.bound(result(finding(50, Severity.BLOCKER)), CHANGED, LATE)));
    }

    @Test
    void aMinorOnTheDeltaIsPostedInALateRound() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(10, Severity.MINOR)), CHANGED, LATE);

        assertEquals(List.of(Severity.MINOR), severities(bounded));
        assertEquals("TEST summary", bounded.summary());
    }

    @Test
    void aMajorOnTheDeltaIsPostedInALateRound() {
        assertEquals(List.of(Severity.MAJOR),
                severities(NewFindingScope.bound(result(finding(10, Severity.MAJOR)), CHANGED, LATE)));
    }

    @Test
    void theSameHeadKeepsOnlyABlockerInALateRound() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(10, Severity.MAJOR), finding(11, Severity.BLOCKER)),
                new InterHeadDiff.SameHead(PRIOR), LATE);

        assertEquals(List.of(Severity.BLOCKER), severities(bounded));
    }

    @Test
    void anUnreachableHeadDropsNothingInALateRound() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(50, Severity.MAJOR), finding(60, Severity.MINOR)),
                new InterHeadDiff.Unreachable(PRIOR), LATE);

        assertEquals(2, bounded.findings().size());
        assertTrue(bounded.summary().contains("could not be compared"), bounded.summary());
    }

    /** A Major alone could have been dropped in a late round, so the unreachable note is written for it too. */
    @Test
    void anUnreachableHeadNotesAMajorInALateRound() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(50, Severity.MAJOR)),
                new InterHeadDiff.Unreachable(PRIOR), LATE);

        assertTrue(bounded.summary().contains("could not be compared"), bounded.summary());
    }

    @Test
    void noRoundIsTodaysRule() {
        assertEquals(List.of(Severity.MAJOR),
                severities(NewFindingScope.bound(result(finding(50, Severity.MAJOR)), CHANGED, null)));
    }

    /**
     * Slice 4: round 1 has a prior head only after a reset (Re-run as full review, a retarget), and that round is a full
     * review, so nothing is bounded. Before slice 4 this case could not arise: a prior head meant a posted review.
     */
    @Test
    void aFirstRoundWithAPriorHeadBoundsNothing() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(50, Severity.MINOR)), CHANGED,
                new ReviewRound(1, 3, ReviewRound.NO_LIMIT));

        assertEquals(List.of(Severity.MINOR), severities(bounded));
        assertEquals("TEST summary", bounded.summary());
    }
}
