package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.harness.HarnessAdapter;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import org.junit.jupiter.api.Test;

import static dev.codespire.runworker.RunDispatcherTest.DRAFT;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/** A specification or plan run whose worker stops before its unit exists. */
class DraftLaunchAtStopTest {

    private final RunLauncher launcher =
            RunLauncherTest.launcher(new RunLauncherTest.FakeRuntime(), new RunLauncherTest.FakeAdapter());

    /**
     * The stop answered for this run while it waited to start. A unit made now would spend on an answer nobody reads, and
     * nothing would stop it before the next worker's watchdog.
     */
    @Test
    void aDraftTheStoppingWorkerAnsweredForCreatesNoUnit() {
        launcher.builder = new RunUnitBuilder() {
            @Override
            BuiltUnit builtReadOnly(RunCommand.ExecuteWorkDraftRun draft, HarnessAdapter harness) {
                return BuiltUnit.direct(null); // the fake runtime never reads it
            }
        };
        launcher.runtime = new RunLauncherTest.FakeRuntime() {
            @Override
            public RunHandle create(RunUnitSpec spec) {
                throw new AssertionError("a unit was created after the stop answered for its run");
            }
        };

        RunResult result = launcher.launchReadOnly(DRAFT, new NoOpRunObserver() {
            @Override
            public void beforeUnit() {
                throw new IllegalStateException("TEST-the worker is stopping");
            }
        });

        assertInstanceOf(RunResult.RunFailed.class, result);
    }
}
