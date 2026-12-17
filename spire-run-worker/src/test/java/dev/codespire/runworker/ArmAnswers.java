package dev.codespire.runworker;

import dev.codespire.runtime.LaneWork;
import dev.codespire.runtime.RunRuntime;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/** The answers in which arms differ, once for every fake runtime here. All default to Docker's. */
abstract class ArmAnswers implements RunRuntime {

    /** What the arm refuses, with its detail. */
    final Map<LaneWork, String> refusals = new EnumMap<>(LaneWork.class);

    /** How long this arm may publish after the agent; zero publishes beside it. */
    Duration publishWindow = Duration.ZERO;

    @Override
    public Optional<String> refusalOf(LaneWork work) {
        return Optional.ofNullable(refusals.get(work));
    }

    @Override
    public Duration publishWindow() {
        return publishWindow;
    }
}
