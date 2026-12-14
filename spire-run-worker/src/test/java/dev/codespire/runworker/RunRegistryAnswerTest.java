package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Set;
import org.junit.jupiter.api.Test;

/** One terminal result for each review run, whoever says it: its own thread or the stopping worker. */
class RunRegistryAnswerTest {

    private static final String RUN = "TEST-run";

    private final RunRegistry registry = new RunRegistry();

    @Test
    void onlyTheFirstAnswerOfARunWins() {
        registry.begin(RUN);

        assertTrue(registry.answer(RUN));
        assertFalse(registry.answerIfOpen(RUN));
        assertTrue(registry.answer(RUN), "the thread that took the answer still holds it");
        assertEquals(Set.of(), registry.unanswered());
    }

    @Test
    void theStoppingWorkersAnswerWinsToo() {
        registry.begin(RUN);

        assertTrue(registry.answerIfOpen(RUN));
        assertFalse(registry.answer(RUN));
    }

    @Test
    void aRunThatNeverBeganMayAlwaysAnswer() {
        assertTrue(registry.answer(RUN));
        assertTrue(registry.answer(RUN));
        assertFalse(registry.answerIfOpen(RUN), "a build is not the stopping worker's to answer for");
    }

    @Test
    void aForgottenRunIsNoLongerUnanswered() {
        registry.begin(RUN);
        assertEquals(Set.of(RUN), registry.unanswered());

        registry.forget(RUN);

        assertEquals(Set.of(), registry.unanswered());
        assertFalse(registry.answerIfOpen(RUN), "a run that is over would get a second result");
    }

    @Test
    void aRunThatBeginsAfterTheStopIsRefusedAndStillSeen() {
        registry.stop();

        assertThrows(IllegalStateException.class, () -> registry.begin(RUN));
        assertEquals(Set.of(RUN), registry.unanswered());
    }
}
