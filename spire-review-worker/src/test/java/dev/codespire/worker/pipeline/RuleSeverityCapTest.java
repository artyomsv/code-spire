package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingCategory;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/** A rule alone is MINOR, MAJOR only for a delivered blocking file, never BLOCKER (review quality increment 4b). */
class RuleSeverityCapTest {

    private static final Set<String> BLOCKING = Set.of(".codespire.d/secrets.md");

    private static Finding finding(Severity severity, FindingCategory category, String rule) {
        return new Finding("src/A.java", new LineRange(3, 3), severity, category, "TEST message", null, rule);
    }

    private static Severity capped(Finding finding) {
        ReviewResult result = new ReviewResult(List.of(finding), "TEST summary", ModelUsage.of("m", 1, 1));
        return RuleSeverityCap.apply(result, BLOCKING).findings().getFirst().severity();
    }

    @Test
    void aRulesFindingWithNoFileIsAtMostMinor() {
        assertEquals(Severity.MINOR, capped(finding(Severity.BLOCKER, FindingCategory.RULES, null)));
        assertEquals(Severity.MINOR, capped(finding(Severity.MAJOR, FindingCategory.RULES, null)));
    }

    @Test
    void aFindingCitingANonBlockingFileIsAtMostMinorWhateverItsCategory() {
        assertEquals(Severity.MINOR, capped(finding(Severity.MAJOR, FindingCategory.CORRECTNESS, ".codespire")));
    }

    @Test
    void aFindingCitingABlockingFileIsAtMostMajor() {
        assertEquals(Severity.MAJOR, capped(finding(Severity.BLOCKER, FindingCategory.RULES, ".codespire.d/secrets.md")));
        assertEquals(Severity.MAJOR, capped(finding(Severity.MAJOR, FindingCategory.RULES, " .codespire.d/secrets.md ")),
                "matched after trimming");
    }

    @Test
    void aFileNameTheModelInventedIsNotBlocking() {
        assertEquals(Severity.MINOR, capped(finding(Severity.MAJOR, FindingCategory.RULES, ".codespire.d/SECRETS.md")));
    }

    @Test
    void theCapNeverRaisesASeverity() {
        assertEquals(Severity.NIT, capped(finding(Severity.NIT, FindingCategory.RULES, ".codespire.d/secrets.md")));
        assertEquals(Severity.INFO, capped(finding(Severity.INFO, FindingCategory.RULES, null)));
    }

    @Test
    void aFindingThatIsNotARuleFindingIsUntouched() {
        assertEquals(Severity.BLOCKER, capped(finding(Severity.BLOCKER, FindingCategory.SECURITY, null)));
        assertEquals(Severity.BLOCKER, capped(finding(Severity.BLOCKER, null, null)));
    }

    @Test
    void aResultWithNothingToLowerIsReturnedAsItIs() {
        ReviewResult result = new ReviewResult(List.of(finding(Severity.MINOR, FindingCategory.RULES, null)), "TEST",
                ModelUsage.of("m", 1, 1));
        assertSame(result, RuleSeverityCap.apply(result, BLOCKING));
    }

    @Test
    void loweringKeepsEveryOtherPartOfTheFinding() {
        Finding original = finding(Severity.BLOCKER, FindingCategory.RULES, ".codespire");
        ReviewResult result = new ReviewResult(List.of(original), "TEST", ModelUsage.of("m", 1, 1))
                .withRuleNotes(List.of("`x` TEST note"));

        ReviewResult capped = RuleSeverityCap.apply(result, BLOCKING);

        assertEquals(original.withSeverity(Severity.MINOR), capped.findings().getFirst());
        assertEquals(List.of("`x` TEST note"), capped.ruleNotes());
    }
}
