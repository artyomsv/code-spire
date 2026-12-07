package dev.codespire.revieweval;

import dev.codespire.contract.review.ModelUsage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

class RunSummaryTest {

    @Test
    void writesOneLinePerHeadAndTheTotals() {
        RunSummary summary = new RunSummary("TEST settings");
        summary.add(new RunSummary.Row("#1 aaaaaaa", "written", List.of(new MeteredCalls.CallRecord("combined",
                ModelUsage.of("TEST-model", 100, 20), 300L, false)), 2));
        summary.add(new RunSummary.Row("#1 bbbbbbb", "failed: TEST", List.of(), null));

        String markdown = summary.markdown(new SpendCap(100_000));

        assertTrue(markdown.contains("| #1 aaaaaaa | written | 1 | 100 | 20 | $0.0030 | 2 |"), markdown);
        assertTrue(markdown.contains("| #1 bbbbbbb | failed: TEST | 0 | 0 | 0 | $0.0000 |  |"), markdown);
        assertTrue(markdown.contains("| **all** | 2 heads | 1 | 100 | 20 | $0.0030 |  |"), markdown);
    }
}
