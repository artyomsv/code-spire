package dev.codespire.orchestrator.factory;

import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** The seat-limit sentences, word for word (design §3.5). */
class SeatSentencesTest {

    private static final Instant BACK = Instant.parse("2026-12-03T10:00:00Z");

    @Test
    void sentencesMatchTheDesign() {
        assertEquals("every Codex seat rests after its usage limit. The first is back at 2026-12-03 10:00 UTC."
                + " No API key is used in its place.", SeatSentences.allResting("codex", BACK));
        assertEquals("the Codex seat TEST-seat reached its usage limit. It rests until 2026-12-03 10:00 UTC."
                + " Re-run the review then, or sign in another seat.",
                SeatSentences.seatLimited("codex", "TEST-seat", BACK));
        assertEquals("the Codex seat TEST-seat reached its usage limit. Re-run the review later, or sign in"
                + " another seat.", SeatSentences.seatLimited("codex", "TEST-seat", null));
        assertEquals("Every Codex seat rests until 2026-12-03 10:00 UTC. Reviews on a seat are refused until then.",
                SeatSentences.seatsRestingAttention("codex", BACK));
    }

    @Test
    void harnessesAreNamedAsPeopleSayThem() {
        assertEquals("Claude Code", SeatSentences.harnessName("claude-code"));
        assertEquals("Claude Code", SeatSentences.harnessName("claude_code"));
        assertEquals("TEST-other", SeatSentences.harnessName("TEST-other"));
    }
}
