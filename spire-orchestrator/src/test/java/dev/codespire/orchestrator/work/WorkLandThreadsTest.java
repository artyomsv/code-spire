package dev.codespire.orchestrator.work;

import dev.codespire.contract.scm.OpenReviewThread;
import dev.codespire.contract.scm.OpenReviewThread.Comment;
import dev.codespire.orchestrator.readmodel.LandThreads.Listed;
import org.junit.jupiter.api.Test;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Whose thread it is, and who spoke last: the two questions before the bot resolves one (artyomsv/code-spire#655). */
class WorkLandThreadsTest {
    private static final String BOT = "900777", PERSON = "900123", MARK = "<!-- land-thread:TEST -->";

    private static boolean mayResolve(String openedBy, Comment... recent) {
        return WorkLandThreads.mayResolve(new OpenReviewThread("TEST-thread", "7001", null, "TEST-file", 3, openedBy, List.of(recent)), BOT);
    }

    @Test void theBotsOwnThreadWithNoReplyMayBeResolved() {
        assertTrue(mayResolve(BOT, new Comment(BOT, "TEST-finding")));
    }
    @Test void aThreadAPersonOpenedIsTheirs() {
        assertFalse(mayResolve(PERSON, new Comment(PERSON, "TEST-question"), new Comment(BOT, "TEST-answer")));
    }
    @Test void aPersonsLastWordKeepsTheThreadOpen() {
        assertFalse(mayResolve(BOT, new Comment(BOT, "TEST-finding"), new Comment(PERSON, "TEST-objection")));
    }
    @Test void aPersonTheBotAnsweredDoesNot() {
        assertTrue(mayResolve(BOT, new Comment(BOT, "TEST-finding"), new Comment(PERSON, "TEST-question"), new Comment(BOT, "TEST-answer")));
    }
    @Test void aPersonWhoSpokeJustBeforeThisAttemptsReplyKeepsItOpen() {
        assertFalse(mayResolve(BOT, new Comment(BOT, "TEST-finding"), new Comment(PERSON, "TEST-objection"), new Comment(BOT, "TEST-reply " + MARK)));
    }
    @Test void aPersonWhoSpokeAfterItDoesToo() {
        assertFalse(mayResolve(BOT, new Comment(BOT, "TEST-finding"), new Comment(BOT, "TEST-reply " + MARK), new Comment(PERSON, "TEST-objection")));
    }
    /** Each attempt writes its own mark, and none of those replies answers the person who spoke before them. */
    @Test void aPersonWhoSpokeBeforeAnEarlierAttemptsReplyKeepsItOpen() {
        assertFalse(mayResolve(BOT, new Comment(BOT, "TEST-finding"), new Comment(PERSON, "TEST-objection"),
                new Comment(BOT, "TEST-reply <!-- land-thread:TEST-earlier -->"), new Comment(BOT, "TEST-reply " + MARK)));
        assertTrue(mayResolve(BOT, new Comment(BOT, "TEST-finding"), new Comment(BOT, "TEST-reply <!-- land-thread:TEST-earlier -->")));
    }
    @Test void anUnknownAuthorIsNeverTakenForTheBot() {
        assertFalse(mayResolve("", new Comment(BOT, "TEST-finding")));
        assertFalse(mayResolve(BOT, new Comment(BOT, "TEST-finding"), new Comment("", "TEST-unknown")));
        assertFalse(mayResolve(BOT));
    }
    @Test void theReplySaysWhyAndCarriesTheMark() {
        assertTrue(WorkLandThreads.reply(new Listed("7001", "docs/TEST.md:3", "MAJOR", true), MARK).contains("It is in a document"));
        String bySeverity = WorkLandThreads.reply(new Listed("7001", "TEST-file:3", "MINOR", false), MARK);
        assertTrue(bySeverity.contains("A minor finding does not block approval"), bySeverity);
        assertTrue(bySeverity.endsWith(MARK));
        assertFalse(bySeverity.contains("Resolved"), "the forge may still refuse the resolve that follows the reply");
    }
}
