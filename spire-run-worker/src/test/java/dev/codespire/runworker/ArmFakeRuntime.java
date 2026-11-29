package dev.codespire.runworker;

import java.time.Duration;
import java.util.Optional;

/**
 * {@link RunLauncherTest.FakeRuntime} with the two answers an arm gives beyond Docker's (M5): what it adds to a run's
 * hold, and whether it refuses the build lane. Both default to Docker's answer.
 */
class ArmFakeRuntime extends RunLauncherTest.FakeRuntime {

    /** What this arm adds to a run beyond its wall clock and drain; the ack budget reads it. */
    Duration holdWindow = Duration.ZERO;

    /** What the arm says about the build lane; empty, as on Docker, unless a test says otherwise. */
    Optional<String> buildLaneRefusal = Optional.empty();

    @Override
    public Optional<String> buildLaneRefusal() {
        return buildLaneRefusal;
    }

    @Override
    public Duration unitHoldWindow() {
        return holdWindow;
    }
}
