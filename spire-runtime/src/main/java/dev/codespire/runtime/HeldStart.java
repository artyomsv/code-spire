package dev.codespire.runtime;

import java.util.Objects;
import java.util.function.BooleanSupplier;

/**
 * What an arm asks before it starts the publisher of a held build ({@link PublicationRuntime#publishHeld(RunHandle, HeldPublish)}).
 * They are separate questions, because the first is asked several times and the second changes something. When a call
 * ends and gave neither {@code marked} nor {@code found}, it started no publisher and read none.
 *
 * @param allowed   whether the publisher may be made, may start, and may go on: no cancel and no revocation
 * @param marked    asked once, after every wait and right before the step from which on the publisher may push: its start, on an
 *                  arm that keeps no mark of its own, and else that arm's own mark. The caller writes down what it needs. False
 *                  when it no longer owns the publication, or stops; then nothing may be started
 * @param mayBeMade asked by such an arm when the publisher of a build on its disk is not here. False when it was here before
 *                  and may have pushed: then no other one is made, and nothing is said about the publication
 * @param found     told instead of {@code marked}, when a publisher of this permit was started before and is only read
 */
public record HeldStart(BooleanSupplier allowed, BooleanSupplier marked, BooleanSupplier mayBeMade, Runnable found) {

    public HeldStart {
        Objects.requireNonNull(allowed, "allowed");
        Objects.requireNonNull(marked, "marked");
        Objects.requireNonNull(mayBeMade, "mayBeMade");
        Objects.requireNonNull(found, "found");
    }

    /** For a caller that need not know whether a publisher was there. */
    public HeldStart(BooleanSupplier allowed, BooleanSupplier marked, BooleanSupplier mayBeMade) {
        this(allowed, marked, mayBeMade, () -> { });
    }

    /** For a permit whose publisher was never started. */
    public HeldStart(BooleanSupplier allowed, BooleanSupplier marked) {
        this(allowed, marked, () -> true);
    }
}
