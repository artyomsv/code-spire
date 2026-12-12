package dev.codespire.worker.pipeline;

import dev.codespire.contract.llm.RoundPrompts;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.diff.UnifiedDiffParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** What a round's review call reads (round-aware re-review, slice 2, spec §3 and §4). */
class ReviewDeltaTest {

    private static final String PRIOR = "1111111111111111111111111111111111111111";
    private static final ReviewRound ROUND1 = new ReviewRound(1, 3, ReviewRound.NO_LIMIT);
    private static final ReviewRound ROUND2 = new ReviewRound(2, 3, ReviewRound.NO_LIMIT);
    private static final ReviewRound ROUND3 = new ReviewRound(3, 3, ReviewRound.NO_LIMIT);
    private static final PriorRun COMPLETE = new PriorRun(PRIOR, null, List.of()).withComplete(true);

    private static final List<FilePatch> WHOLE = UnifiedDiffParser.parse("""
            diff --git a/src/A.java b/src/A.java
            --- a/src/A.java
            +++ b/src/A.java
            @@ -1,1 +1,2 @@
             a0
            +a1
            diff --git a/src/B.java b/src/B.java
            --- a/src/B.java
            +++ b/src/B.java
            @@ -1,1 +1,2 @@
             b0
            +b1
            """);
    private static final List<FilePatch> DELTA = List.of(WHOLE.getFirst());

    private static InterHeadDiff.Changed cut() {
        return new InterHeadDiff.Changed(PRIOR, Map.of("src/A.java", Set.of(2)), DELTA, true);
    }

    @Test
    void noRoundReadsTheWholeChange() {
        assertEquals(new ReviewDelta(WHOLE, ""), ReviewDelta.of(cut(), null, COMPLETE, WHOLE));
    }

    @Test
    void roundOneReadsTheWholeChange() {
        assertEquals(new ReviewDelta(WHOLE, ""), ReviewDelta.of(cut(), ROUND1, COMPLETE, WHOLE));
    }

    @Test
    void roundTwoReadsTheDeltaWithoutSeverity() {
        assertEquals(new ReviewDelta(DELTA, RoundPrompts.text(PRIOR, false), PRIOR),
                ReviewDelta.of(cut(), ROUND2, COMPLETE, WHOLE));
    }

    @Test
    void roundThreeReadsTheDeltaWithSeverity() {
        assertEquals(new ReviewDelta(DELTA, RoundPrompts.text(PRIOR, true), PRIOR),
                ReviewDelta.of(cut(), ROUND3, COMPLETE, WHOLE));
    }

    @Test
    void sameHeadReadsTheWholeChange() {
        assertEquals(new ReviewDelta(WHOLE, RoundPrompts.SEVERITY),
                ReviewDelta.of(new InterHeadDiff.SameHead(PRIOR), ROUND3, COMPLETE, WHOLE));
    }

    @Test
    void unreachablePriorHeadReadsTheWholeChangeAndKeepsTheSeveritySentence() {
        assertEquals(new ReviewDelta(WHOLE, RoundPrompts.SEVERITY),
                ReviewDelta.of(new InterHeadDiff.Unreachable(PRIOR), ROUND3, COMPLETE, WHOLE));
    }

    @Test
    void aDeltaOutsideThePullRequestsFilesReadsTheWholeChange() {
        InterHeadDiff.Changed outside = new InterHeadDiff.Changed(PRIOR, Map.of(), List.of(), true);
        assertEquals(new ReviewDelta(WHOLE, ""), ReviewDelta.of(outside, ROUND2, COMPLETE, WHOLE));
    }

    @Test
    void anUnusablePullRequestDiffReadsTheWholeChange() {
        InterHeadDiff.Changed uncut = new InterHeadDiff.Changed(PRIOR, Map.of("src/A.java", Set.of(2)), DELTA, false);
        assertEquals(new ReviewDelta(WHOLE, ""), ReviewDelta.of(uncut, ROUND2, COMPLETE, WHOLE));
    }

    @Test
    void anIncompletePriorReviewReadsTheWholeChange() {
        assertEquals(new ReviewDelta(WHOLE, ""),
                ReviewDelta.of(cut(), ROUND2, COMPLETE.withComplete(false), WHOLE));
        assertEquals(new ReviewDelta(WHOLE, ""), ReviewDelta.of(cut(), ROUND2, null, WHOLE));
    }

    @Test
    void aPriorHeadThatIsNotACommitIdReadsTheWholeChange() {
        InterHeadDiff.Changed odd = new InterHeadDiff.Changed("main", Map.of("src/A.java", Set.of(2)), DELTA, true);
        assertEquals(new ReviewDelta(WHOLE, ""), ReviewDelta.of(odd, ROUND2, COMPLETE, WHOLE));
    }
}
