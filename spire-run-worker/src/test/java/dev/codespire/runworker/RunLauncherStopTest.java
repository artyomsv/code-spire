package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.harness.HarnessAdapter;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What a wait for the runtime answers after a stop has begun is no result, whether it returned or threw. */
class RunLauncherStopTest {

    private static final RuntimeException INTERRUPTED = new IllegalStateException("TEST interrupted");

    private boolean isStopping;

    private Runnable duringCreate = () -> { };

    private Runnable duringSalvage = () -> { };

    private Runnable whenTheAgentEnded = () -> { };

    private final RunObserver observer = new NoOpRunObserver() {
        @Override
        public void agentEnded() {
            whenTheAgentEnded.run();
        }

        @Override
        public boolean isAbandoned() {
            return isStopping;
        }
    };

    private final HeldRunLauncherTest.HeldRuntime runtime = new HeldRunLauncherTest.HeldRuntime() {
        @Override
        public RunHandle create(RunUnitSpec unit) {
            lifecycle.add("create");
            duringCreate.run();
            return new RunHandle(HeldRunLauncherTest.COMMAND.runId(), "TEST-unit");
        }

        @Override
        public RunHandle createHeld(RunUnitSpec unit, PublicationKey key) {
            RunHandle created = super.createHeld(unit, key);
            duringCreate.run();
            return created;
        }

        @Override
        public Finalization salvage(RunHandle handle) {
            Finalization ended = super.salvage(handle);
            duringSalvage.run();
            return ended;
        }
    };

    private final RunLauncher launcher = RunLauncherTest.launcher(runtime, new RunLauncherTest.FakeAdapter());

    @BeforeEach
    void anyUnit() {
        launcher.builder = new RunUnitBuilder() {
            @Override
            BuiltUnit built(RunCommand.ExecuteRun command, RunCommand wrapper, HarnessAdapter adapter) {
                return BuiltUnit.direct(null); // the TEST arm reads no topology
            }
        };
    }

    @AfterEach
    void threads() {
        launcher.stopStreams();
    }

    private void stops() {
        isStopping = true;
    }

    private void stopsAndThrows() {
        isStopping = true;
        throw INTERRUPTED;
    }

    private RunResult build() {
        return launcher.launchHeld(HeldRunLauncherTest.COMMAND, observer, unit -> { });
    }

    private RunResult fix() {
        return launcher.launch(HeldRunLauncherTest.COMMAND.execution(), observer);
    }

    @Test
    void aWorkerThatAlreadyStopsCreatesNothing() {
        isStopping = true;

        assertThrows(WorkerStopped.class, this::build);
        assertThrows(WorkerStopped.class, this::fix);
        assertEquals(List.of(), runtime.lifecycle);
    }

    @Test
    void aUnitThatWasMadeDuringTheStopIsNotRead() {
        duringCreate = this::stops;

        assertThrows(WorkerStopped.class, this::build);
        assertEquals(List.of("create-held"), runtime.lifecycle);
    }

    @Test
    void aCreateThatTheStopInterruptedIsNoFailedStart() {
        duringCreate = this::stopsAndThrows;

        assertThrows(WorkerStopped.class, this::build);
        assertThrows(WorkerStopped.class, this::fix);
    }

    @Test
    void anAgentThatEndedDuringTheStopHasNoResult() {
        duringSalvage = this::stops;

        assertThrows(WorkerStopped.class, this::build);
        assertEquals(List.of("create-held", "salvage"), runtime.lifecycle);
    }

    /** The logs are read after the agent, and that wait is interrupted too. */
    @Test
    void aStopWhileTheLogsAreReadLeavesTheUnit() {
        whenTheAgentEnded = this::stops;

        assertThrows(WorkerStopped.class, this::fix);
        assertEquals(List.of(), runtime.destroyed);
    }

    @Test
    void aFixWhoseWaitTheStopInterruptedIsNeitherLostNorDestroyed() {
        duringSalvage = this::stopsAndThrows;

        assertThrows(WorkerStopped.class, this::fix);
        assertEquals(List.of("create", "salvage"), runtime.lifecycle);
        assertEquals(List.of(), runtime.destroyed);
    }

    /** The other half: without a stop the same throw is this run's result. */
    @Test
    void withoutAStopTheSameThrowIsAResult() {
        duringSalvage = () -> {
            throw INTERRUPTED;
        };

        assertInstanceOf(RunResult.RunFailed.class, fix());
    }
}
