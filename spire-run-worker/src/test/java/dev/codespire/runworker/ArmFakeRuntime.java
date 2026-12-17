package dev.codespire.runworker;

import dev.codespire.runtime.LaneWork;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/**
 * {@link RunLauncherTest.FakeRuntime} with the two answers an arm gives beyond Docker's (M5): what it adds to a run's
 * hold, and which build lane work it refuses. Both default to Docker's answer.
 */
class ArmFakeRuntime extends RunLauncherTest.FakeRuntime {

    /** What this arm adds to a run beyond its wall clock and drain; the ack budget reads it. */
    Duration holdWindow = Duration.ZERO;

    /** What the arm refuses, with its detail; nothing, as on Docker, unless a test says otherwise. */
    final Map<LaneWork, String> refusals = new EnumMap<>(LaneWork.class);

    @Override
    public Optional<String> refusalOf(LaneWork work) {
        return Optional.ofNullable(refusals.get(work));
    }

    @Override
    public Duration unitHoldWindow() {
        return holdWindow;
    }
}
