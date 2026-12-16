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
 * The round limit and the full round after a reset, through {@link NewFindingScope#bound}, which every review path
 * calls: the API path, the harness finish and the agent merge. From the limit a new Blocker is posted anywhere, a new
 * Major on a changed line, and the rest is counted and never listed
 * (docs/superpowers/specs/2026-12-16-round-limit-blockers-and-majors-design.md §1, §2).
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
    void atTheLimitABlockerAnywhereAndAMajorOnTheDeltaArePosted() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(50, Severity.BLOCKER), finding(10, Severity.MAJOR),
                finding(10, Severity.MINOR), finding(50, Severity.MAJOR)), CHANGED, AT_LIMIT);

        assertEquals(List.of(finding(50, Severity.BLOCKER), finding(10, Severity.MAJOR)), bounded.findings());
        assertEquals(0, bounded.limitHeld());
    }

    /** The count is the note; nothing is listed, so the posted body has no list to read as work owed. */
    @Test
    void theFindingsNotPostedAreCountedAndNeverListed() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(10, Severity.MINOR), finding(50, Severity.MAJOR)),
                CHANGED, AT_LIMIT);

        assertTrue(bounded.findings().isEmpty());
        assertEquals(List.of(), bounded.listed());
        assertTrue(bounded.summary().endsWith("\n\n> **Note:** 2 new findings were not posted: from the round limit "
                + "(round 8) only a new Blocker, or a new Major on a line changed since `1111111`, is posted. They do "
                + "not block."), bounded.summary());
        assertFalse(DroppedFindingsNote.summaryAndList(bounded).contains("listed here"),
                DroppedFindingsNote.summaryAndList(bounded));
    }

    @Test
    void oneFindingNotPostedIsCountedInTheSingular() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(10, Severity.MINOR)), CHANGED, AT_LIMIT);

        assertTrue(bounded.summary().contains("1 new finding was not posted"), bounded.summary());
        assertTrue(bounded.summary().endsWith("It does not block."), bounded.summary());
    }

    @Test
    void aMinorOnTheDeltaAtTheLimitIsNotPosted() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(10, Severity.MINOR)), CHANGED, AT_LIMIT);

        assertTrue(bounded.findings().isEmpty());
    }

    @Test
    void aMajorOffTheDeltaAtTheLimitIsNotPosted() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(50, Severity.MAJOR)), CHANGED, AT_LIMIT);

        assertTrue(bounded.findings().isEmpty());
    }

    /** A force-push: the earlier head cannot be compared, so every line counts as changed. */
    @Test
    void anUnknownDeltaAtTheLimitPostsEveryMajor() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(50, Severity.MAJOR), finding(50, Severity.MINOR)),
                new InterHeadDiff.Unreachable(PRIOR), AT_LIMIT);

        assertEquals(List.of(Severity.MAJOR), severities(bounded));
        assertFalse(bounded.summary().contains(" since `"), bounded.summary());
    }

    @Test
    void atTheLimitWithNoPriorHeadEveryMajorIsPosted() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(50, Severity.MAJOR)), new InterHeadDiff.NotBounded(),
                AT_LIMIT);

        assertEquals(List.of(Severity.MAJOR), severities(bounded));
    }

    /** A same-head Re-run: no line changed, so only a Blocker is posted. */
    @Test
    void aSameHeadAtTheLimitPostsOnlyABlocker() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(50, Severity.MAJOR), finding(50, Severity.BLOCKER)),
                new InterHeadDiff.SameHead(PRIOR), AT_LIMIT);

        assertEquals(List.of(Severity.BLOCKER), severities(bounded));
    }

    /** A Never repository reaches the limit too, and its note names the round, never "round 0". */
    @Test
    void theLimitNoteOnANeverRepositoryNamesNoRoundZero() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(10, Severity.MINOR)), CHANGED,
                new ReviewRound(8, ReviewRound.NEVER, 8));

        assertTrue(bounded.summary().contains("(round 8)"), bounded.summary());
        assertFalse(bounded.summary().contains("round 0"), bounded.summary());
    }

    @Test
    void aResultWithNothingToDropAtTheLimitIsUnchanged() {
        ReviewResult posted = result(finding(50, Severity.BLOCKER), finding(10, Severity.MAJOR));

        assertSame(posted, NewFindingScope.bound(posted, CHANGED, AT_LIMIT));
    }

    /** The control: one round before the limit, a Minor on the delta is posted. */
    @Test
    void theRoundBeforeTheLimitPostsAMinorOnTheDelta() {
        ReviewResult bounded = NewFindingScope.bound(result(finding(10, Severity.MINOR)), CHANGED,
                new ReviewRound(7, 3, 8));

        assertEquals(List.of(Severity.MINOR), severities(bounded));
    }
}
