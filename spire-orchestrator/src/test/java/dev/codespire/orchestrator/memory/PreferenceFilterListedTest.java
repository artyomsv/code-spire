package dev.codespire.orchestrator.memory;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingCategory;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.RepoRef;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

/**
 * A learned preference hides a listed finding too (artyomsv/code-spire#529): the new findings a re-review bound did not
 * post travel as {@link ReviewResult#listed()} and are drawn at post time, so the filter must reach them. A hidden
 * listed finding is counted in the posted body's line and never written as a suppression.
 */
class PreferenceFilterListedTest {

    private static final RepoRef REPO = new RepoRef("TEST-WS", "TEST-REPO");
    private static final Finding COVERED = finding("src/test/TEST-Hidden.java");
    private static final Finding UNCOVERED = finding("src/main/TEST-Shown.java");

    private final PreferenceFilter filter = new PreferenceFilter();

    @BeforeEach
    void onePreference() {
        // The only method the filter reaches; every other one would open a real database (CLAUDE.md, Gotchas).
        filter.preferences = new LearnedPreferences() {
            @Override
            public List<Preference> approvedFor(String workspace, String slug) {
                return List.of(preference(7L, Severity.NIT), preference(8L, Severity.MAJOR));
            }
        };
    }

    @Test
    void aCoveredListedFindingIsRemovedAndCountedButNotSuppressed() {
        PreferenceFilter.Filtered filtered = filter.apply(REPO, result(List.of(UNCOVERED), List.of(COVERED, UNCOVERED)));

        assertEquals(List.of(UNCOVERED), filtered.result().listed());
        assertEquals(List.of(UNCOVERED), filtered.result().findings());
        assertEquals(List.of(), filtered.suppressed());
        assertEquals(1, filtered.listedHidden());
        assertEquals(1, filtered.suppressedCount());
    }

    @Test
    void aResultWithNoPostedFindingStillHasItsListFiltered() {
        PreferenceFilter.Filtered filtered = filter.apply(REPO, result(List.of(), List.of(COVERED)));

        assertEquals(List.of(), filtered.result().listed());
        assertEquals(1, filtered.suppressedCount());
    }

    @Test
    void anUncoveredListedFindingStaysAndTheResultIsNotRebuilt() {
        ReviewResult original = result(List.of(), List.of(UNCOVERED));

        PreferenceFilter.Filtered filtered = filter.apply(REPO, original);

        assertSame(original, filtered.result());
        assertEquals(0, filtered.suppressedCount());
    }

    @Test
    void theCountNamesPostedAndListedFindingsTogether() {
        PreferenceFilter.Filtered filtered = filter.apply(REPO, result(List.of(COVERED), List.of(COVERED)));

        assertEquals(1, filtered.suppressed().size());
        assertEquals(List.of(), filtered.result().findings());
        assertEquals(List.of(), filtered.result().listed());
        assertEquals(2, filtered.suppressedCount());
    }

    /**
     * The round limit's held findings come first in {@code listed} (RoundLimitScope): a held Major a preference hides
     * no longer holds the review for a person who is not shown it.
     */
    @Test
    void aHiddenHeldMajorLowersLimitHeld() {
        ReviewResult held = result(List.of(), List.of(major("src/test/TEST-Held.java"))).withLimitHeld(1);

        assertEquals(0, filter.apply(REPO, held).result().limitHeld());
    }

    /** Only the first {@code limitHeld} entries are held: a hidden finding after them leaves the count alone. */
    @Test
    void aHiddenListedFindingAfterTheHeldOnesKeepsLimitHeld() {
        ReviewResult held = result(List.of(), List.of(major("src/main/TEST-Held.java"), COVERED)).withLimitHeld(1);

        PreferenceFilter.Filtered filtered = filter.apply(REPO, held);

        assertEquals(1, filtered.listedHidden());
        assertEquals(1, filtered.result().limitHeld());
    }

    private static LearnedPreferences.Preference preference(long id, Severity severity) {
        return new LearnedPreferences.Preference(id, LearnedPreferences.SCOPE_GLOBAL, "", FindingCategory.NAMING.name(),
                "**/test/**", severity.name(), LearnedPreferences.APPROVED, 0, 0, 0);
    }

    private static Finding finding(String path) {
        return new Finding(path, new LineRange(1, 1), Severity.NIT, FindingCategory.NAMING, "TEST message", null);
    }

    private static Finding major(String path) {
        return new Finding(path, new LineRange(1, 1), Severity.MAJOR, FindingCategory.NAMING, "TEST message", null);
    }

    private static ReviewResult result(List<Finding> posted, List<Finding> listed) {
        return new ReviewResult(posted, "TEST summary", null).withListed(listed);
    }
}
