package dev.codespire.runworker;

import static dev.codespire.runworker.RunLauncherTest.COMMAND;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.UnitNotStartedException;
import dev.codespire.runtime.UnitRefusedException;
import org.junit.jupiter.api.Test;

/** M5: how a create that an arm refused, or whose unit never started, is reported (RunFailures.ofCreateFailure). */
class RunLauncherCreateFailureTest {

    private final RunLauncherTest.FakeRuntime runtime = new RunLauncherTest.FakeRuntime();

    private final RunLauncher launcher = RunLauncherTest.launcher(runtime, new RunLauncherTest.FakeAdapter());

    private RunResult.RunFailed launched() {
        return assertInstanceOf(RunResult.RunFailed.class, launcher.launch(COMMAND, RunObserver.IGNORING));
    }

    /** An arm that refuses the spec created nothing, and the same command is refused again. */
    @Test
    void aUnitTheArmRefusesIsBadCommandWithItsDetail() {
        runtime.createFails = new UnitRefusedException(COMMAND.runId(), "TEST-detail");

        RunResult.RunFailed failed = launched();

        assertEquals("BAD_COMMAND", failed.cause());
        assertEquals("TEST-detail", failed.detail());
        assertFalse(failed.retryable());
    }

    @Test
    void aUnitThatDidNotStartIsRuntimeUnavailableWithItsDetail() {
        runtime.createFails = UnitNotStartedException.runtime("TEST-not-started");

        RunResult.RunFailed failed = launched();

        assertEquals("RUNTIME_UNAVAILABLE", failed.cause());
        assertEquals("TEST-not-started", failed.detail());
    }

    @Test
    void aUnitWhoseImageCouldNotBePulledIsImageUnavailable() {
        runtime.createFails = UnitNotStartedException.imageProblem("TEST-image-missing");

        RunResult.RunFailed failed = launched();

        assertEquals("IMAGE_UNAVAILABLE", failed.cause());
        assertEquals("TEST-image-missing", failed.detail());
    }
}
