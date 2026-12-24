package dev.codespire.runtime;

import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * What an arm asks before it starts the publisher of a held build ({@link PublicationRuntime#publishHeld}). They are two
 * questions, because the first is asked several times and the second changes something.
 *
 * @param allowed whether the publisher may be made, may start, and may go on: no cancel and no revocation
 * @param marked  asked by an arm that keeps no mark of its own, once the publisher exists and right before it is started:
 *                writes down that this permit's publisher starts now, and may push from here on. False when this caller no
 *                longer owns the publication; then nothing may be started
 */
public record HeldStart(BooleanSupplier allowed, BooleanSupplier marked) {

    public HeldStart {
        Objects.requireNonNull(allowed, "allowed");
        Objects.requireNonNull(marked, "marked");
    }
}
