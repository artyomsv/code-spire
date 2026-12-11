package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.DecidedFinding;
import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.DroppedMatch;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.ChangeType;
import dev.codespire.contract.scm.FilePatch;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** Round-aware re-review, slice 3: a new finding that matches a declined one is not posted, and is named. */
class DeclinedMatchTest {

    private static final Decline BY_DEV = new Decline(Decline.Source.REPLY, "TEST-dev", "dev");
    private static final DecidedFinding DECLINED = new DecidedFinding("TEST-1", "src/A.java", 20, Severity.MAJOR,
            "The cache is never cleared after a failed write", FindingVerdict.Status.ACKNOWLEDGED, "TEST note",
            BY_DEV);

    private static Finding finding(String path, int line, Severity severity, String message) {
        return new Finding(path, new LineRange(line, line), severity, message, null);
    }

    private static ReviewResult result(Finding... findings) {
        return new ReviewResult(List.of(findings), "TEST summary", null);
    }

    private static ReviewResult drop(ReviewResult result, DecidedFinding... decided) {
        return DeclinedMatch.drop(result, List.of(decided), new InterHeadDiff.NotBounded());
    }

    @Test
    void aFindingNearADeclinedLineWithSharedWordsIsDropped() {
        Finding near = finding("src/A.java", 23, Severity.MAJOR, "Cache not cleared when the write fails");

        ReviewResult out = drop(result(near), DECLINED);

        assertEquals(List.of(), out.findings());
        assertEquals(List.of(new DroppedMatch("src/A.java", 23, Severity.MAJOR,
                "Cache not cleared when the write fails")), out.declinedMatched());
    }

    @Test
    void aFindingNearADeclinedLineAboutSomethingElseIsKept() {
        Finding other = finding("src/A.java", 21, Severity.MAJOR, "Integer overflow in the retry counter");

        assertEquals(List.of(other), drop(result(other), DECLINED).findings());
    }

    @Test
    void fourLinesAwayIsKept() {
        Finding far = finding("src/A.java", 24, Severity.MAJOR, "Cache not cleared on a timeout");

        assertEquals(List.of(far), drop(result(far), DECLINED).findings());
    }

    @Test
    void aSimilarMessageIsDroppedAnywhereInTheFile() {
        Finding moved = finding("src/A.java", 90, Severity.MINOR, "The cache is never cleared after a failed write.");

        assertEquals(List.of(), drop(result(moved), DECLINED).findings());
    }

    @Test
    void aDifferentFileIsKept() {
        Finding elsewhere = finding("src/B.java", 20, Severity.MAJOR, "The cache is never cleared after a failed write");

        assertEquals(List.of(elsewhere), drop(result(elsewhere), DECLINED).findings());
    }

    @Test
    void aRenamedFileIsFollowed() {
        Finding renamed = finding("src/Renamed.java", 20, Severity.MAJOR,
                "The cache is never cleared after a failed write");
        InterHeadDiff diff = new InterHeadDiff.Changed("TEST-prior", Map.of("src/Renamed.java", Set.of(1)),
                List.of(new FilePatch("src/A.java", "src/Renamed.java", ChangeType.RENAMED, null, false, false,
                        List.of())), false);

        assertEquals(List.of(), DeclinedMatch.drop(result(renamed), List.of(DECLINED), diff).findings());
    }

    @Test
    void aBlockerIsNeverDropped() {
        Finding blocker = finding("src/A.java", 20, Severity.BLOCKER, "The cache is never cleared after a failed write");

        assertEquals(List.of(blocker), drop(result(blocker), DECLINED).findings());
    }

    @Test
    void anEntryWithoutDeclineMatchesNothing() {
        DecidedFinding legacy = new DecidedFinding("src/A.java", 20, Severity.MAJOR,
                "The cache is never cleared after a failed write", FindingVerdict.Status.ACKNOWLEDGED, "TEST note");
        ReviewResult input = result(finding("src/A.java", 20, Severity.MAJOR,
                "The cache is never cleared after a failed write"));

        assertSame(input, drop(input, legacy));
    }

    @Test
    void codeSpansAndPunctuationAreNotWords() {
        assertEquals(Set.of("call", "before", "close"), DeclinedMatch.words("Call `flush()` before close!"));
    }
}
