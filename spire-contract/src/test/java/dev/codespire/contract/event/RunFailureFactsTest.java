package dev.codespire.contract.event;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunFailureFactsTest {

    @Test
    void aLongTextIsCutAndALongIdentifierIsDropped() {
        RunFailureFacts facts = new RunFailureFacts("c".repeat(500), "m".repeat(5_000), "s".repeat(500), "r".repeat(500), null);

        assertEquals(RunFailureFacts.MAX_CODE_CHARS, facts.code().length());
        assertEquals(RunFailureFacts.MAX_MESSAGE_CHARS, facts.message().length());
        assertTrue(facts.message().endsWith("\u2026"), facts.message());
        assertNull(facts.sessionId(), "a part of an identifier names nothing");
        assertNull(facts.requestId());
    }

    @Test
    void aCutNeverLeavesHalfACharacter() {
        String message = "m".repeat(RunFailureFacts.MAX_MESSAGE_CHARS - 2) + "\uD83D\uDE00".repeat(3);

        String cut = new RunFailureFacts(null, message, null, null, null).message();

        assertFalse(cut.chars().anyMatch(unit -> Character.isSurrogate((char) unit)), "the pair is dropped whole");
        assertTrue(cut.endsWith("\u2026"));
    }

    @Test
    void blankIsNotAFact() {
        assertEquals(RunFailureFacts.NONE, new RunFailureFacts(" ", "", "\t", "", null));
        assertSame(RunFailureFacts.NONE, RunFailureFacts.orNone(null));
    }

    @Test
    void thePushIsAddedBesideTheOtherFacts() {
        assertEquals(new RunFailureFacts("TEST_code", "TEST", "TEST-s", "TEST-r", true),
                new RunFailureFacts("TEST_code", "TEST", "TEST-s", "TEST-r", null).withPushed(true));
    }

    /** The caps of /fix read it, so nobody may say it by leaving it out. */
    @Test
    void onlyWhoSaysSoWasBeforeTheStart() {
        assertTrue(RunFailureFacts.BEFORE_START.withPushed(false).saysBeforeStart());
        assertFalse(RunFailureFacts.NONE.saysBeforeStart());
        assertNull(new RunFailureFacts("TEST_code", null, null, null, null).beforeStart());
    }

    @ParameterizedTest
    @EnumSource(RunFailureCause.class)
    void everyCauseHasATitleOfItsOwnThatIsASentenceAndNotACode(RunFailureCause cause) {
        String title = cause.title();
        assertTrue(title.contains(" ") && Character.isUpperCase(title.charAt(0)), title);
        assertFalse(title.contains("_") || title.endsWith("."), title);
        assertEquals(1, Arrays.stream(RunFailureCause.values()).filter(other -> other.title().equals(title)).count(), title);
    }

    @Test
    void aWireValueIsDescribedByItsTitleAndItsCode() {
        assertEquals("The agent stopped with an error [AGENT_FAILED]", RunFailureCause.describe("HARNESS_EXIT_NONZERO"));
        assertEquals(RunFailureCause.UNCLASSIFIED.title() + " [TEST_NEW]", RunFailureCause.describe("TEST_NEW"));
        assertEquals(RunFailureCause.UNCLASSIFIED.title() + " [UNCLASSIFIED]", RunFailureCause.describe(null));
    }
}
