package dev.codespire.runworker;

import java.time.Duration;

/**
 * {@link RunLauncherTest.FakeRuntime} of an arm that adds time to a run's hold (M5); none, as on Docker, unless a test
 * says otherwise. {@link ArmAnswers} holds the arm's other answers.
 */
class ArmFakeRuntime extends RunLauncherTest.FakeRuntime {

    /** What this arm adds to a run beyond its wall clock and drain; the ack budget reads it. */
    Duration holdWindow = Duration.ZERO;

    @Override
    public Duration unitHoldWindow() {
        return holdWindow;
    }
}
