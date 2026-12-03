package dev.codespire.orchestrator.factory;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/**
 * The one vocabulary for seat-limit sentences: a refused run, a review note, a seat that reached its limit, an
 * attention row. One place, so the times and the wording never drift between them (design §3.5).
 */
public final class SeatSentences {

    private static final DateTimeFormatter UTC = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'", Locale.ROOT)
            .withZone(ZoneOffset.UTC);

    private SeatSentences() {
    }

    /** A moment as the dashboard and the notes show it: {@code 2026-12-03 10:00 UTC}. */
    public static String utc(Instant at) {
        return UTC.format(at);
    }

    /** The harness as a person names it; an id nobody named stays as it is. */
    public static String harnessName(String harness) {
        return switch (harness) {
            case "codex" -> "Codex";
            case "claude-code", "claude_code" -> "Claude Code";
            default -> harness;
        };
    }

    /** Every seat rests: the run is refused and no API key is used in its place. */
    public static String allResting(String harness, Instant returnsAt) {
        return "every " + harnessName(harness) + " seat rests after its usage limit. The first is back at "
                + utc(returnsAt) + ". No API key is used in its place.";
    }

    /** One seat reached its limit during a run; {@code restingUntil} is null when the vendor named no time. */
    public static String seatLimited(String harness, String label, Instant restingUntil) {
        String head = "the " + harnessName(harness) + " seat " + label + " reached its usage limit. ";
        if (restingUntil == null) return head + "Re-run the review later, or sign in another seat.";
        return head + "It rests until " + utc(restingUntil) + ". Re-run the review then, or sign in another seat.";
    }

    /** The attention row's sentence when every seat of a harness rests. */
    public static String seatsRestingAttention(String harness, Instant until) {
        return "Every " + harnessName(harness) + " seat rests until " + utc(until)
                + ". Reviews on a seat are refused until then.";
    }
}
