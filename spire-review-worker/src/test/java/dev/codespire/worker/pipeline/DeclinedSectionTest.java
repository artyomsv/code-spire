package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.DecidedFinding;
import dev.codespire.contract.review.Decline;
import dev.codespire.contract.review.DroppedMatch;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.Severity;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Round-aware re-review, slice 3: the body names every declined finding and how it was declined (spec §7). */
class DeclinedSectionTest {

    private static DecidedFinding declined(String thread, int line, Severity severity, Decline decline) {
        return new DecidedFinding(thread, "src/A.java", line, severity, "TEST message",
                FindingVerdict.Status.ACKNOWLEDGED, "TEST note", decline);
    }

    @Test
    void eachSourceHasItsWords() {
        String lines = DeclinedSection.lines(List.of(
                declined("t-1", 4, Severity.MAJOR, new Decline(Decline.Source.REPLY, "TEST-1", "dev")),
                declined("t-2", 9, Severity.MINOR, new Decline(Decline.Source.THREAD_RESOLVED, "TEST-2", "owner")),
                declined("t-3", 12, Severity.MINOR, new Decline(Decline.Source.RECONCILE, "TEST-3", null)),
                declined("t-4", 15, Severity.NIT, null)));

        assertEquals("\n\n**Declined (4):** `src/A.java:4` (Major), withdrawn after a reply by `dev`; "
                + "`src/A.java:9` (Minor), thread resolved by `owner`; "
                + "`src/A.java:12` (Minor), declined in the thread by a person; "
                + "`src/A.java:15` (Nit), declined.", lines);
    }

    @Test
    void elevenEntriesListTenAndOneMore() {
        List<DecidedFinding> many = new ArrayList<>();
        for (int i = 1; i <= 11; i++) {
            many.add(declined("t-" + i, i, Severity.MINOR, new Decline(Decline.Source.REPLY, "TEST-1", "dev")));
        }

        String lines = DeclinedSection.lines(many);

        assertTrue(lines.startsWith("\n\n**Declined (11):** "), lines);
        assertTrue(lines.endsWith("`src/A.java:10` (Minor), withdrawn after a reply by `dev`, and 1 more."), lines);
    }

    @Test
    void aThreadIsListedOnce() {
        Decline decline = new Decline(Decline.Source.REPLY, "TEST-1", "dev");

        assertTrue(DeclinedSection.lines(List.of(declined("t-1", 4, Severity.MAJOR, decline),
                declined("t-1", 4, Severity.MAJOR, decline))).startsWith("\n\n**Declined (1):** "));
    }

    @Test
    void nothingDeclinedWritesNothing() {
        assertEquals("", DeclinedSection.lines(List.of()));
        assertEquals("", DeclinedSection.matched(List.of()));
    }

    @Test
    void theMatchedNoteNamesEachDroppedFinding() {
        String note = DeclinedSection.matched(List.of(new DroppedMatch("src/A.java", 23, Severity.MAJOR,
                "TEST cache not cleared")));

        assertEquals("> **Note:** 1 finding matched a declined finding and was not posted:\n"
                + "> - `src/A.java:23` (Major): TEST cache not cleared\n\n", note);
    }
}
