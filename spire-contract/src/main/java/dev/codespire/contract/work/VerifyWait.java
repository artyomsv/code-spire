package dev.codespire.contract.work;

import java.time.Duration;
import java.time.Instant;

/**
 * How long a check that was sent is waited for. One rule for both sides: past it the orchestrator reports the check as
 * {@code verify_could_not_run}, and a run worker that finds the command only then does not begin it, because nobody waits
 * for its result any more (artyomsv/code-spire#678). The orchestrator counts it once, when it claims the check, stores it and
 * sends it along; a check from before that has no such end, and each side counts from the time that it knows.
 */
public final class VerifyWait {

    /** Room past the check's own limit for queueing, an image pull and the result's way back. */
    public static final Duration GRACE = Duration.ofMinutes(15);

    private VerifyWait() {
    }

    /** From the moment that the check was claimed for sending. */
    public static Duration of(long limitSeconds) {
        return GRACE.plusSeconds(limitSeconds);
    }

    public static boolean isOver(Instant end, Instant now) {
        return !end.isAfter(now);
    }
}
