package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.harness.HarnessAdapter;
import dev.codespire.harness.TokenBucket;
import dev.codespire.harness.UsageReport;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RunHandle;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A held build on an arm that gates after the agent, and then parks the unit. */
class LatePublishHeldTest {
    private static final String REFUSED =
            "{\"event\":\"gate_refused\",\"blocked\":[{\"path\":\"TEST-file\",\"kind\":\"MODIFIED\"}]}";

    /** Prints the gate's lines when asked to publish, and records the gate and the park in {@code lifecycle}. */
    private static final class GateArm extends HeldRunLauncherTest.HeldRuntime {
        List<String> gate = List.of(HeldRunLauncherTest.CHECKPOINT);
        Map<String, String> given;
        Runnable duringTheGate = () -> { };
        PublishEnd end = PublishEnd.ended();
        RuntimeException gateFails;
        RuntimeException parkFails;

        @Override
        public Duration publishWindow() {
            return Duration.ofSeconds(1);
        }

        @Override
        public PublishEnd publish(RunHandle handle, Map<String, String> store, Consumer<String> lines) {
            lifecycle.add("gate");
            given = store;
            gate.forEach(lines);
            duringTheGate.run();
            if (gateFails != null) {
                throw gateFails;
            }
            return end;
        }

        @Override
        public void attach(RunHandle handle, LogChannel channel, Consumer<String> lines) {
            if (channel == LogChannel.PUBLISHER) {
                throw new AssertionError("this arm has no publisher beside the agent");
            }
        }

        @Override
        public void park(RunHandle handle) {
            lifecycle.add("park");
            if (parkFails != null) {
                throw parkFails;
            }
        }
    }

    private static final class Observer extends NoOpRunObserver {
        boolean stopped;
        volatile boolean abandoned;
        Runnable whenAsked = () -> { };

        @Override
        public boolean isAbandoned() {
            return abandoned;
        }

        @Override
        public Map<String, String> storeEnvironment(StoreReport seen) {
            return Map.of("TEST_STORE", "TEST-link");
        }

        @Override
        public boolean mayPublish() {
            whenAsked.run();
            return !stopped;
        }
    }

    private final GateArm arm = new GateArm();
    private final Observer observer = new Observer();
    private final RunLauncherTest.FakeAdapter adapter = new RunLauncherTest.FakeAdapter();
    private final RunLauncher launcher = RunLauncherTest.launcher(arm, adapter);

    @BeforeEach
    void fixture() {
        adapter.usage = UsageReport.of(Map.of(TokenBucket.INPUT, 7L));
        launcher.builder = new RunUnitBuilder() {
            @Override
            BuiltUnit builtHeld(RunCommand.ExecuteWorkRun command, HarnessAdapter harness) {
                return BuiltUnit.direct(null); // the TEST arm reads no topology
            }
        };
    }

    @AfterEach
    void threads() {
        launcher.stopStreams();
    }

    private RunResult launch() {
        return launcher.launchHeld(HeldRunLauncherTest.COMMAND, observer, unit -> { });
    }

    @Test
    void aGateThatAStopInterruptedIsNeitherParkedNorCalledAFailure() {
        arm.duringTheGate = () -> observer.abandoned = true;
        arm.gateFails = new IllegalStateException("TEST interrupted");

        assertThrows(WorkerStopped.class, this::launch);

        assertEquals(List.of("create-held", "salvage", "gate"), arm.lifecycle);
        assertTrue(arm.destroyed.isEmpty());
    }

    /** The records are read, a report is sent and the database is asked, all before the gate starts. */
    @Test
    void noGateStartsOnceTheWorkerStops() {
        observer.whenAsked = () -> observer.abandoned = true;

        assertThrows(WorkerStopped.class, this::launch);

        assertEquals(List.of("create-held", "salvage"), arm.lifecycle);
    }

    @Test
    void theGateRunsAfterTheRecordsAreReadAndTheUnitIsParkedLast() {
        RunResult.RunWorkReady ready = assertInstanceOf(RunResult.RunWorkReady.class, launch());

        assertEquals(HeldRunLauncherTest.HEAD, ready.head());
        assertEquals(List.of("create-held", "salvage", "gate", "park"), arm.lifecycle);
        assertEquals(List.of("create-held", "salvage"), arm.egressReadAfter,
                "park deletes the proxy pod, and its records with it");
        assertTrue(arm.destroyed.isEmpty());
    }

    @Test
    void onlyTheGateIsToldHowToSendTheBuild() {
        launch();

        assertEquals(Map.of("TEST_STORE", "TEST-link"), arm.given);
    }

    @Test
    void aGateThatSaidNothingIsAPublisherFailureAndNeverAnUnknownPush() {
        arm.gate = List.of();

        assertPublisherFailed(launch());
    }

    @Test
    void aGateThatNeverStartedIsAPublisherFailure() {
        arm.gate = List.of();
        arm.end = PublishEnd.notStarted("TEST-quota");

        RunResult.RunFailed failed = assertPublisherFailed(launch());

        assertEquals(LatePublish.GATE_NOT_CLEAN + "TEST-quota", failed.detail(), "the run page needs the gate's reason");
    }

    /** A gate that was killed may not have reached the last bundle, so the checkpoint it printed is not the build's. */
    @Test
    void aCheckpointFromAGateThatDidNotEndCleanlyIsNotReady() {
        arm.end = PublishEnd.unread("TEST-killed");

        RunResult.RunFailed failed = assertPublisherFailed(launch());

        assertTrue(failed.detail().contains("TEST-killed"), failed.detail());
    }

    @Test
    void aGateThatThrowsIsNotReady() {
        arm.gateFails = new IllegalStateException("TEST-api away");

        assertPublisherFailed(launch());
    }

    @Test
    void aRefusedGateIsARefusedBuild() {
        arm.gate = List.of(HeldRunLauncherTest.CHECKPOINT, REFUSED);

        assertTrue(assertInstanceOf(RunResult.RunFinished.class, launch()).refused());
    }

    /** The gate's Secret holds the write credential: none is made for a build that somebody stopped. */
    @Test
    void aStoppedBuildGetsNoGateAndIsParked() {
        observer.stopped = true;

        assertPublisherFailed(launch());

        assertEquals(List.of("create-held", "salvage", "park"), arm.lifecycle);
    }

    @Test
    void aBuildThatCannotBeParkedIsNotReadyAndKeepsItsUsage() {
        arm.parkFails = new IllegalStateException("TEST-secret stays");
        arm.gate = List.of(HeldRunLauncherTest.SUMMARY, HeldRunLauncherTest.CHECKPOINT);

        RunResult.RunFailed failed = assertPublisherFailed(launch());

        assertTrue(failed.detail().startsWith(UnitRelease.NOT_PARKED), failed.detail());
        assertEquals(List.of("LEFT T1: TEST-reason"), failed.stepSummary().deviations(), "the new failure keeps the summary");
    }

    @Test
    void aFailedBuildIsParkedToo() {
        arm.gate = List.of();

        launch();

        assertEquals("park", arm.lifecycle.getLast());
    }

    @Test
    void anUnobservedAgentIsStoppedAndKeptAndNotParked() {
        arm.finalization = Finalization.faulted("TEST unknown agent");

        assertFalse(launch() instanceof RunResult.RunWorkReady);

        assertTrue(arm.lifecycle.contains("cancel"), arm.lifecycle.toString());
        assertFalse(arm.lifecycle.contains("park"), arm.lifecycle.toString());
    }

    private static RunResult.RunFailed assertPublisherFailed(RunResult result) {
        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, result);
        assertEquals("PUBLISHER_FAILED", failed.cause(), failed.detail());
        assertEquals(Map.of("INPUT", 7L), failed.tokenUsage());
        return failed;
    }
}
