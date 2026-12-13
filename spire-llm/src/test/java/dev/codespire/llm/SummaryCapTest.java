package dev.codespire.llm;

import dev.codespire.contract.llm.Completion;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The model summary's cap, where the answer is parsed (artyomsv/code-spire#529, review of PR artyomsv/code-spire#542). */
class SummaryCapTest {

    @Test
    void aShortSummaryIsKeptAndNoneIsEmpty() {
        String summary = "TEST a short summary";
        assertSame(summary, SummaryCap.capped(summary));
        assertEquals("", SummaryCap.capped(null));
    }

    @Test
    void aLongSummaryIsCutAtTheCapAndSaysSoWithoutBlamingTheForge() {
        String capped = SummaryCap.capped("TEST a long summary line\n".repeat(5_000));
        assertTrue(SummaryCap.escapedBytes(capped) <= SummaryCap.CAP_BYTES);
        assertTrue(capped.contains("this summary was cut to its size cap"), capped);
        assertFalse(capped.contains("forge"));
    }

    @Test
    void theCapCountsWhatEscapingAdds() {
        String capped = SummaryCap.capped("TEST <b> and <i> in the prose\n".repeat(2_000));
        assertTrue(SummaryCap.escapedBytes(capped) <= SummaryCap.CAP_BYTES,
                "escaped " + SummaryCap.escapedBytes(capped));
    }

    @Test
    void manyAngleBracketsStillLeaveTheProseAndTheNote() {
        String capped = SummaryCap.capped("<".repeat(11_000) + "TEST".repeat(250));
        assertTrue(SummaryCap.escapedBytes(capped) <= SummaryCap.CAP_BYTES);
        assertTrue(capped.startsWith("<<<"), "the prose is kept, not emptied");
        assertTrue(capped.contains("this summary was cut to its size cap"));
    }

    @Test
    void aLongFirstLineThatEscapesOverTheCapIsCutInside() {
        String capped = SummaryCap.capped("a<".repeat(9_500) + "\n" + "b".repeat(3_000));
        assertTrue(SummaryCap.escapedBytes(capped) <= SummaryCap.CAP_BYTES, "escaped " + SummaryCap.escapedBytes(capped));
        assertTrue(capped.startsWith("a<a<"), "part of the first line is kept, not emptied");
        assertTrue(capped.contains("this summary was cut to its size cap"), "and the cut is named");
    }

    @Test
    void theParserCapsTheSummaryBeforeAnyNoteIsAdded() {
        String answer = "{\"summary\":\"" + "TEST prose. ".repeat(4_000) + "\",\"findings\":[]}";
        ReviewResult parsed = FindingsParser.parse(new Completion(answer, ModelUsage.of("m", 1, 1), false));
        assertTrue(SummaryCap.escapedBytes(parsed.summary()) <= SummaryCap.CAP_BYTES);
        assertTrue(parsed.summary().contains("this summary was cut to its size cap"));
    }
}
