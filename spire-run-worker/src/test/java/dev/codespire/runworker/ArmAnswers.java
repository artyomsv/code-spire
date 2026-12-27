package dev.codespire.runworker;

import dev.codespire.runtime.LaneWork;
import dev.codespire.runtime.RunRuntime;
import java.time.Duration;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;

/** The answers in which arms differ, once for every fake runtime here. All but the internet default to Docker's. */
abstract class ArmAnswers implements RunRuntime {

    /** What the arm refuses, with its detail. */
    final Map<LaneWork, String> refusals = new EnumMap<>(LaneWork.class);

    /** How long this arm may wait for removals; none, as on Docker. */
    final Map<LaneWork, Duration> removals = new EnumMap<>(LaneWork.class);

    /** How long this arm may look for an image; no limit to count, as on Docker. */
    Duration describeWindow = Duration.ZERO;

    /** How long this arm may publish after the agent; zero publishes beside it. */
    Duration publishWindow = Duration.ZERO;

    /** Whether a build with no internet setting keeps the deployment's; the port's own default unless a test says so. */
    boolean keepsInstalledInternet;

    @Override
    public boolean keepsInstalledInternet() {
        return keepsInstalledInternet;
    }

    @Override
    public Optional<String> refusalOf(LaneWork work) {
        return Optional.ofNullable(refusals.get(work));
    }

    @Override
    public Duration removalWindow(LaneWork work) {
        return removals.getOrDefault(work, Duration.ZERO);
    }

    @Override
    public Duration describeWindow() {
        return describeWindow;
    }

    @Override
    public Duration publishWindow() {
        return publishWindow;
    }
}
