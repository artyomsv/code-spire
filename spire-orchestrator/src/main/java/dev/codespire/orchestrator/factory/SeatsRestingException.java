package dev.codespire.orchestrator.factory;

import java.time.Instant;

/**
 * Every seat of a harness rests after its usage limit. An {@link IllegalStateException} whose message is the stable
 * token {@code subscription_resting}, so a work item's stored reason keeps working; a caller that can show more (a
 * harness review's note) reads {@link #runRefusal()}.
 */
public final class SeatsRestingException extends IllegalStateException {

    private final String harness;
    private final Instant returnsAt;

    public SeatsRestingException(String harness, Instant returnsAt) {
        super("subscription_resting");
        this.harness = harness;
        this.returnsAt = returnsAt;
    }

    public Instant returnsAt() {
        return returnsAt;
    }

    /** The sentence a refused review run carries. */
    public String runRefusal() {
        return SeatSentences.allResting(harness, returnsAt);
    }
}
