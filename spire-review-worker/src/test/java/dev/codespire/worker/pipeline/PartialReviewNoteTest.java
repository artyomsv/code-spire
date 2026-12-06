package dev.codespire.worker.pipeline;

import dev.codespire.contract.review.FailedAgent;
import dev.codespire.contract.review.ReviewResult;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The summary's note on review agents that did not finish (review agents spec §6, increment 2). */
class PartialReviewNoteTest {

    @Test
    void namesEachFailedAgent() {
        ReviewResult result = new ReviewResult(List.of(), "TEST summary", null).withFailedAgents(List.of(
                new FailedAgent("tests", "no answer before the deadline"),
                new FailedAgent(FailedAgent.COMBINED, "the call failed: TEST\nsecond line")));

        String note = PartialReviewNote.markdown(result);

        assertTrue(note.startsWith("> **Not every agent finished:**"), note);
        assertTrue(note.contains("> - `tests`: no answer before the deadline\n"), note);
        assertTrue(note.contains("> - `(combined call)`: the call failed: TEST second line\n"), note);
    }

    @Test
    void noFailedAgentAddsNothing() {
        ReviewResult result = new ReviewResult(List.of(), "TEST summary", null);

        assertEquals("", PartialReviewNote.markdown(result));
    }
}
