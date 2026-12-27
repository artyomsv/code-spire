package dev.codespire.orchestrator.readmodel;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The one line a work item shows of a finding's text. */
class PullRequestFindingsLineTest {

    @Test
    void theFirstLineWithTextIsShown() {
        assertEquals("TEST first", PullRequestFindings.firstLine("\n  \n  TEST first  \nTEST second"));
        assertEquals("", PullRequestFindings.firstLine(null));
        assertEquals("", PullRequestFindings.firstLine("  \n "));
    }

    @Test
    void aLongLineIsCutBetweenCharacters() {
        String wide = "\uD83D\uDE80"; // one character that takes two Java chars
        assertEquals(wide.repeat(PullRequestFindings.MAX_LINE),
                PullRequestFindings.firstLine(wide.repeat(PullRequestFindings.MAX_LINE)));
        assertEquals(wide.repeat(PullRequestFindings.MAX_LINE) + "\u2026",
                PullRequestFindings.firstLine(wide.repeat(PullRequestFindings.MAX_LINE + 1)));
    }
}
