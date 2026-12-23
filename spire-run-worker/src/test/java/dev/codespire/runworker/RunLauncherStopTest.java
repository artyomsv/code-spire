package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.harness.HarnessAdapter;
import dev.codespire.runtime.EgressAttempt;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What a wait for the runtime answers after a stop has begun is no result, whether it returned or threw. */
class RunLauncherStopTest {

    private static final RuntimeException INTERRUPTED = new IllegalStateException("TEST interrupted");

    private volatile boolean isStopping;

    private Runnable duringTheLogs = () -> { };

    private Runnable duringCreate = () -> { };

    private Runnable duringSalvage = () -> { };

    private Runnable whenTheAgentEnded = () -> { };

    private Runnable whenAnnounced = () -> { };

    private Runnable duringTheRecords = () -> { };

    private Runnable duringDestroy = () -> { };

    private boolean isDecided;

    private final RunObserver observer = new NoOpRunObserver() {
        @Override
        public void unitCreated(String unitId, RunNotes notes) {
            whenAnnounced.run();
        }

        @Override
        public void resultDecided() {
            isDecided = true;
        }

        @Override
        public void agentEnded() {
            whenTheAgentEnded.run();
        }

        @Override
        public boolean isAbandoned() {
            return isStopping && !isDecided;
        }
    };

    private final HeldRunLauncherTest.HeldRuntime runtime = new HeldRunLauncherTest.HeldRuntime() {
        @Override
        public void attach(RunHandle handle, LogChannel channel, Consumer<String> lines) {
            super.attach(handle, channel, lines);
            duringTheLogs.run();
        }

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

        @Override
        public List<EgressAttempt> egressOf(RunHandle handle) {
            duringTheRecords.run();
            return super.egressOf(handle);
        }

        @Override
        public void park(RunHandle handle) {
            lifecycle.add("park");
        }

        @Override
        public void destroy(RunHandle handle) {
            duringDestroy.run();
            super.destroy(handle);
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

    /** The announcement waits for the broker. An interrupt there would fail the salvage, which kills the agent. */
    @Test
    void aStopDuringTheAnnouncementReadsNoAgent() {
        whenAnnounced = this::stops;

        assertThrows(WorkerStopped.class, this::build);
        assertThrows(WorkerStopped.class, this::fix);
        assertFalse(runtime.lifecycle.contains("salvage"), runtime.lifecycle.toString());
    }

    /** The logs are read after the agent, and that wait is interrupted too. */
    @Test
    void aStopWhileTheLogsAreReadLeavesTheUnitAndItsRecords() throws Exception {
        CountDownLatch agentEnded = new CountDownLatch(1);
        CountDownLatch logsRead = new CountDownLatch(1);
        duringTheLogs = () -> HeldBuildFixture.await(logsRead);
        whenTheAgentEnded = agentEnded::countDown;
        CompletableFuture<Throwable> ended = CompletableFuture.supplyAsync(() -> assertThrows(Throwable.class, this::build));
        HeldBuildFixture.await(agentEnded);

        stops();
        logsRead.countDown();

        assertInstanceOf(WorkerStopped.class, ended.get(30, TimeUnit.SECONDS));
        assertEquals(List.of("create-held", "salvage"), runtime.lifecycle);
        assertNull(runtime.egressReadAfter, "the records may be read and reported only for a run that goes on");
    }

    /** With a publisher beside the agent nothing else waits between the records and the end of the unit. */
    @Test
    void aStopWhileTheRecordsAreReadEndsNoUnit() {
        duringTheRecords = this::stops;

        assertThrows(WorkerStopped.class, this::build);
        assertThrows(WorkerStopped.class, this::fix);
        assertFalse(runtime.lifecycle.contains("park"), runtime.lifecycle.toString());
        assertEquals(List.of(), runtime.destroyed);
    }

    /** Its unit is gone, so nothing but this result can say how the run ended. */
    @Test
    void aStopWhileTheUnitIsRemovedKeepsTheResult() {
        duringDestroy = this::stops;

        assertNotNull(fix());
        assertEquals(1, runtime.destroyed.size());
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
