package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.FindingCategory;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.Severity;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.IntStream;

import static dev.codespire.contract.review.Severity.BLOCKER;
import static dev.codespire.contract.review.Severity.INFO;
import static dev.codespire.contract.review.Severity.MAJOR;
import static dev.codespire.contract.review.Severity.MINOR;
import static dev.codespire.contract.review.Severity.NIT;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What each round posts (severity ladder, docs/superpowers/specs/2026-12-17-severity-ladder-and-follow-up-issue-design.md),
 * through {@link NewFindingScope#bound}, which the API path, the harness finish and the agent merge all call.
 */
class SeverityLadderScopeTest {

    private static final String PRIOR = "1111111111111111111111111111111111111111";
    private static final int CHANGED_LINE = 10;
    private static final int OTHER_LINE = 50;
    private static final InterHeadDiff CHANGED = new InterHeadDiff.Changed(PRIOR,
            Map.of("a.java", Set.of(CHANGED_LINE), "docs/a.md", Set.of(CHANGED_LINE)));

    private static ReviewRound ladder(int number) {
        return new ReviewRound(number, 2, 4);
    }

    private static Finding code(int line, Severity severity) {
        return new Finding("a.java", new LineRange(line, line), severity, "TEST message " + line, null);
    }

    private static Finding document(Severity severity, FindingCategory category) {
        return new Finding("docs/a.md", new LineRange(CHANGED_LINE, CHANGED_LINE), severity, category, "TEST document",
                null);
    }

    private static ReviewResult result(Finding... findings) {
        return new ReviewResult(List.of(findings), "TEST summary", ModelUsage.of("m", 1, 1));
    }

    private static List<Finding> posted(ReviewRound round, InterHeadDiff diff, Finding... findings) {
        return NewFindingScope.bound(result(findings), diff, round).findings();
    }

    @Test
    void roundOnePostsEverything() {
        ReviewResult all = result(code(OTHER_LINE, MINOR), code(OTHER_LINE, MAJOR), document(MINOR, null));

        assertSame(all, NewFindingScope.bound(all, CHANGED, ladder(1)));
    }

    @Test
    void fromTheMajorThresholdAMajorOnAChangedLineAndABlockerAnywhereArePosted() {
        assertEquals(List.of(code(CHANGED_LINE, MAJOR), code(OTHER_LINE, BLOCKER)), posted(ladder(2), CHANGED,
                code(CHANGED_LINE, MAJOR), code(OTHER_LINE, MAJOR), code(CHANGED_LINE, MINOR),
                code(OTHER_LINE, BLOCKER)));
    }

    @Test
    void fromTheBlockerThresholdOnlyABlockerIsPosted() {
        assertEquals(List.of(code(OTHER_LINE, BLOCKER)),
                posted(ladder(4), CHANGED, code(CHANGED_LINE, MAJOR), code(OTHER_LINE, BLOCKER)));
        assertEquals(List.of(code(CHANGED_LINE, MAJOR)), posted(ladder(3), CHANGED, code(CHANGED_LINE, MAJOR)),
                "the control: one round earlier the same Major is posted");
    }

    /** A force push that could not be compared: every line counts as changed, and the severity rule still holds. */
    @Test
    void anUnknownDeltaKeepsTheSeverityRule() {
        InterHeadDiff unknown = new InterHeadDiff.Unreachable(PRIOR);

        ReviewResult bounded = NewFindingScope.bound(result(code(OTHER_LINE, MAJOR), code(OTHER_LINE, MINOR)), unknown,
                ladder(2));

        assertEquals(List.of(code(OTHER_LINE, MAJOR)), bounded.findings());
        assertTrue(bounded.summary().contains("could not be compared"), bounded.summary());
        assertEquals(List.of(), posted(ladder(4), unknown, code(OTHER_LINE, MAJOR)));
    }

    @Test
    void aSameHeadRerunPostsOnlyABlocker() {
        assertEquals(List.of(code(CHANGED_LINE, BLOCKER)), posted(ladder(2), new InterHeadDiff.SameHead(PRIOR),
                code(CHANGED_LINE, MAJOR), code(CHANGED_LINE, BLOCKER)));
    }

    @Test
    void aDocumentFindingIsPostedInRoundOneOnly() {
        Finding major = document(MAJOR, null);

        assertEquals(List.of(major), posted(ladder(1), CHANGED, major));
        assertEquals(List.of(), posted(ladder(2), CHANGED, major));
        assertEquals(List.of(), posted(new ReviewRound(2, 0, 0), CHANGED, major), "with no threshold too");
    }

    @Test
    void aDocumentIsCodeWhereDocumentsMayBlock() {
        Finding major = document(MAJOR, null);

        assertEquals(List.of(major), posted(new ReviewRound(2, 2, 4, true), CHANGED, major));
    }

    @Test
    void aSecretInADocumentIsPostedInEveryRound() {
        Finding secret = document(BLOCKER, FindingCategory.SECURITY);

        assertEquals(List.of(secret), posted(ladder(1), CHANGED, secret));
        assertEquals(List.of(secret), posted(ladder(5), CHANGED, secret));
    }

    /** The orchestrator counts a document finding only as a Blocker, so any other Blocker there is lowered here. */
    @Test
    void aDocumentBlockerThatIsNoSecurityFindingBecomesAMajor() {
        Finding wrong = document(BLOCKER, null);

        assertEquals(List.of(MAJOR), posted(ladder(1), CHANGED, wrong).stream().map(Finding::severity).toList());
        assertEquals(List.of(), posted(ladder(4), CHANGED, wrong));
        assertEquals(List.of(wrong), posted(new ReviewRound(4, 2, 4, true), CHANGED, wrong));
        assertEquals(List.of(wrong), posted(null, CHANGED, wrong), "no round known: the rule before the ladder");
    }

    @Test
    void anAgentFileIsNoDocument() {
        Finding agentFile = new Finding("CLAUDE.md", new LineRange(1, 1), BLOCKER, "TEST", null);

        assertEquals(List.of(agentFile), posted(ladder(4), CHANGED, agentFile));
    }

    @Test
    void withoutThresholdsTheScopeBoundAloneApplies() {
        assertEquals(List.of(code(OTHER_LINE, MAJOR), code(CHANGED_LINE, MINOR)), posted(new ReviewRound(9, 0, 0),
                CHANGED, code(OTHER_LINE, MAJOR), code(CHANGED_LINE, MINOR), code(OTHER_LINE, MINOR)));
    }

    /** The body counts every finding not posted and lists none; the ones worth a later look are kept as data. */
    @Test
    void whatIsNotPostedIsCountedAndKeptButNeverListed() {
        ReviewResult bounded = NewFindingScope.bound(result(code(CHANGED_LINE, MINOR), code(OTHER_LINE, MAJOR),
                code(CHANGED_LINE, NIT), code(CHANGED_LINE, INFO)), CHANGED, ladder(4));

        assertEquals("TEST summary\n\n> **Note:** 4 new findings were not posted. They do not block and need no change "
                + "in this pull request.", bounded.summary());
        assertEquals(List.of(), bounded.listed());
        assertEquals(List.of(code(OTHER_LINE, MAJOR), code(CHANGED_LINE, MINOR)), bounded.deferred());
        assertEquals(bounded.summary(), DroppedFindingsNote.summaryAndList(bounded));
    }

    @Test
    void theMostSevereFiftyAreKept() {
        Finding[] many = IntStream.range(0, 60).mapToObj(i -> code(100 + i, i < 55 ? MINOR : MAJOR))
                .toArray(Finding[]::new);

        List<Finding> deferred = NewFindingScope.bound(result(many), CHANGED, ladder(4)).deferred();

        assertEquals(50, deferred.size());
        assertEquals(5, deferred.stream().filter(finding -> finding.severity() == MAJOR).count());
        assertEquals(MAJOR, deferred.getFirst().severity());
    }
}
