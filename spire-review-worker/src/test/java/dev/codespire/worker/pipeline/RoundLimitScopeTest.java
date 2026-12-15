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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The round limit and the full round after a reset (round-aware re-review slice 4), through {@link NewFindingScope#bound},
 * which every review path calls: the API path, the harness finish and the agent merge.
 */
class RoundLimitScopeTest {

    private static final String PRIOR = "1111111111111111111111111111111111111111";
    private static final ReviewRound AT_LIMIT = new ReviewRound(8, 3, 8);
    private static final ReviewRound FULL_AFTER_RESET = new ReviewRound(1, 3, 8);
    private static final InterHeadDiff CHANGED = new InterHeadDiff.Changed(PRIOR, Map.of("a.java", Set.of(10)));
    private static final InterHeadDiff NOTHING_CHANGED = new InterHeadDiff.Changed(PRIOR, Map.of());

    private static Finding finding(int line, Severity severity) {
        return new Finding("a.java", new LineRange(line, line), severity, "TEST message " + line, null);
    }

    private static ReviewResult result(Finding... findings) {
        return new ReviewResult(List.of(findings), "TEST summary", ModelUsage.of("m", 1, 1));
    }

    private static List<Severity> severities(ReviewResult result) {
        return result.findings().stream().map(Finding::severity).toList();
    }

    @Test
    void aFullRoundAfterAResetKeepsEveryFinding() {
        ReviewResult whole = result(finding(50, Severity.MINOR));

        assertSame(whole, NewFindingScope.bound(whole, NOTHING_CHANGED, FULL_AFTER_RESET));
    }

    @Test
    void atTheLimitOnlyABlockerIsPosted() {
        ReviewResult held = NewFindingScope.bound(result(finding(50, Severity.BLOCKER), finding(10, Severity.MAJOR),
                finding(10, Severity.MINOR)), CHANGED, AT_LIMIT);

        assertEquals(List.of(Severity.BLOCKER), severities(held));
        assertEquals(1, held.limitHeld());
        assertTrue(held.summary().contains("2 new findings were not posted: this pull request reached the round limit "
                + "(round 8)"), held.summary());
        assertTrue(held.summary().endsWith("whether they matter."), held.summary());
        assertFalse(held.summary().contains("listed here"), held.summary());
        assertEquals(List.of(finding(10, Severity.MAJOR), finding(10, Severity.MINOR)), held.listed());
        assertFalse(held.summary().contains("> - "), held.summary());
        assertTrue(DroppedFindingsNote.summaryAndList(held).contains("`a.java:10` (Major)"));
    }

    /**
     * The held findings come first in {@code listed}, then the rest in review order: the orchestrator's preference
     * filter lowers {@code limitHeld} by the hidden ones among the first {@code limitHeld} (artyomsv/code-spire#529).
     */
    @Test
    void theHeldFindingsAreListedFirst() {
        ReviewResult held = NewFindingScope.bound(result(finding(10, Severity.MINOR), finding(50, Severity.MAJOR),
                finding(10, Severity.MAJOR)), CHANGED, AT_LIMIT);

        assertEquals(1, held.limitHeld());
        assertEquals(List.of(finding(10, Severity.MAJOR), finding(10, Severity.MINOR), finding(50, Severity.MAJOR)),
                held.listed());
    }

    /** Over the body budget the note is the count alone, says nothing is listed, and lists nothing. */
    @Test
    void aLongSummaryAtTheLimitGetsTheCountAlone() {
        ReviewResult longSummary = new ReviewResult(List.of(finding(10, Severity.MINOR)),
                "TEST " + "s".repeat(NewFindingScope.BODY_BUDGET), ModelUsage.of("m", 1, 1));

        ReviewResult held = NewFindingScope.bound(longSummary, CHANGED, AT_LIMIT);

        assertTrue(held.summary().endsWith("whether it matters."), held.summary());
        assertEquals(List.of(), held.listed());
    }

    @Test
    void aMajorOffTheDeltaAtTheLimitIsListedButNotHeldBack() {
        ReviewResult held = NewFindingScope.bound(result(finding(50, Severity.MAJOR)), CHANGED, AT_LIMIT);

        assertTrue(held.findings().isEmpty());
        assertEquals(0, held.limitHeld());
        assertTrue(DroppedFindingsNote.summaryAndList(held).contains("`a.java:50` (Major)"));
    }

    @Test
    void aMinorOnTheDeltaAtTheLimitIsListedAndDoesNotHold() {
        ReviewResult held = NewFindingScope.bound(result(finding(10, Severity.MINOR)), CHANGED, AT_LIMIT);

        assertTrue(held.findings().isEmpty());
        assertEquals(0, held.limitHeld());
    }

    @Test
    void anUnknownDeltaAtTheLimitCountsEveryMajor() {
        ReviewResult held = NewFindingScope.bound(result(finding(50, Severity.MAJOR)),
                new InterHeadDiff.Unreachable(PRIOR), AT_LIMIT);

        assertTrue(held.findings().isEmpty());
        assertEquals(1, held.limitHeld());
    }

    @Test
    void atTheLimitWithNoPriorHeadOnlyABlockerIsPosted() {
        ReviewResult held = NewFindingScope.bound(result(finding(50, Severity.MAJOR)), new InterHeadDiff.NotBounded(),
                AT_LIMIT);

        assertTrue(held.findings().isEmpty());
        assertEquals(1, held.limitHeld());
    }

    @Test
    void aSameHeadAtTheLimitHoldsNothingBack() {
        ReviewResult held = NewFindingScope.bound(result(finding(50, Severity.MAJOR)), new InterHeadDiff.SameHead(PRIOR),
                AT_LIMIT);

        assertTrue(held.findings().isEmpty());
        assertEquals(0, held.limitHeld());
    }

    /** A Never repository reaches the limit too, and its note names the round, never "round 0". */
    @Test
    void theLimitNoteOnANeverRepositoryNamesNoRoundZero() {
        ReviewResult held = NewFindingScope.bound(result(finding(10, Severity.MAJOR)), CHANGED,
                new ReviewRound(8, ReviewRound.NEVER, 8));

        assertEquals(1, held.limitHeld());
        assertFalse(held.summary().contains("round 0"), held.summary());
        assertFalse(held.summary().contains("From round 0"), held.summary());
    }

    @Test
    void aBlockerOnlyResultAtTheLimitIsUnchanged() {
        ReviewResult blocker = result(finding(50, Severity.BLOCKER));

        assertSame(blocker, NewFindingScope.bound(blocker, CHANGED, AT_LIMIT));
    }

    /** The control: one round before the limit, a Major on the delta is posted. */
    @Test
    void theRoundBeforeTheLimitPostsAMajorOnTheDelta() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(10, Severity.MAJOR)), CHANGED,
                new ReviewRound(7, 3, 8));

        assertEquals(List.of(Severity.MAJOR), severities(bounded));
        assertEquals(0, bounded.limitHeld());
    }
}
