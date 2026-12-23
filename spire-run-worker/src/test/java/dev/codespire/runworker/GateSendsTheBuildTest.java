package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RunHandle;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.OptionalLong;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** A whole held build on an arm whose gate runs after the agent and sends the build itself, as the cluster's does. */
class GateSendsTheBuildTest extends KeptWorkUploadsCase {

    /** The checkpoint first, then what the gate said about the store. */
    private final class GateArm extends HeldRunLauncherTest.HeldRuntime {
        private final List<String> prints;
        private PublishEnd end = PublishEnd.ended();
        private long began;
        private Map<String, String> given;
        private boolean wereScrubbed;
        private Runnable duringTheGate = () -> { };

        private GateArm(String says) {
            this(List.of(HeldRunLauncherTest.CHECKPOINT, PROVED.replace(HeldBuildFixture.HEAD, HeldRunLauncherTest.HEAD), says));
        }

        private GateArm(List<String> prints) {
            this.prints = prints;
        }

        @Override public Duration publishWindow() {
            return Duration.ofMinutes(16);
        }

        @Override public void attach(RunHandle handle, LogChannel channel, Consumer<String> lines) { }

        @Override public PublishEnd publish(RunHandle handle, Map<String, String> store, Consumer<String> lines) {
            began = System.nanoTime();
            lifecycle.add("gate");
            given = store;
            wereScrubbed = LiveSecrets.holds(RUN + LiveSecrets.STORE);
            prints.forEach(lines);
            duringTheGate.run();
            return end;
        }

        @Override public boolean storeKeptWork(RunHandle handle, Map<String, String> environment, Consumer<String> lines) {
            throw new AssertionError("the gate had the link, so nothing else sends the build");
        }

        @Override public void park(RunHandle handle) {
            lifecycle.add("park");
        }
    }

    private RunResult.RunWorkReady ready(GateArm arm, RunCommand.ExecuteWorkRun command) {
        return assertInstanceOf(RunResult.RunWorkReady.class, launched(command, arm, HeldRunLauncherTest.CHECKPOINT));
    }

    @Test
    void aConfirmedUploadIsReadyInTheStoreAndTheUnitIsParkedAfterIt() {
        sizes = List.of(OptionalLong.of(4096));
        GateArm arm = new GateArm(STORED);

        RunResult.RunWorkReady ready = ready(arm, FOR_THE_STORE);

        assertEquals(HeldIn.store(FakeStoredBuilds.STORE), ready.heldIn());
        assertEquals(List.of(4096L), recorded);
        assertEquals("park", arm.lifecycle.getLast());
        assertEquals(LINK, arm.given.get("SPIRE_STORE_PUT_URL"));
        assertTrue(arm.wereScrubbed, "the log hides them before a container has them");
        assertEquals(Duration.ofMinutes(16), linkLife);
        assertFalse(ready.toString().contains(SIGNATURE) || ready.toString().contains(DATA_KEY));
    }

    /** Refused, hung past its time, gone from the store, and of another size: each build is as good as before. */
    @Test
    void anUploadThatFailedIsReadyOnTheDiskAndSaysWhy() {
        assertReadyOnDisk("access_denied", "{\"event\":\"store_failed\",\"cause\":\"access_denied\"}");
        assertReadyOnDisk("no_time", "{\"event\":\"store_failed\",\"cause\":\"no_time\"}");
        assertReadyOnDisk(HeldIn.NO_REPORT, "plain text");
        assertReadyOnDisk(KeptWorkUploads.NOT_CONFIRMED, STORED);
        sizes = List.of(OptionalLong.of(1));
        assertReadyOnDisk(KeptWorkUploads.WRONG_SIZE, STORED);
        assertTrue(recorded.isEmpty());
    }

    private void assertReadyOnDisk(String why, String says) {
        GateArm arm = new GateArm(says);

        assertEquals(HeldIn.disk(why), ready(arm, FOR_THE_STORE).heldIn());

        assertEquals("park", arm.lifecycle.getLast());
    }

    private static String done(String head) {
        return "{\"event\":\"gate_done\",\"head\":\"" + head + "\"}";
    }

    /** What a gate said, and how its container ended after that. */
    private static GateArm killed(GateArm arm, PublishEnd end) {
        arm.end = end;
        return arm;
    }

    /** Every bundle had passed, so a node that was drained during the upload costs the copy and not the build. */
    @Test
    void aGateThatIsKilledWhileItSendsLeavesTheBuildReadyOnTheDisk() {
        GateArm arm = killed(new GateArm(List.of(HeldRunLauncherTest.CHECKPOINT, done(HeldRunLauncherTest.HEAD))),
                PublishEnd.unread("TEST-killed"));

        RunResult.RunWorkReady ready = ready(arm, FOR_THE_STORE);

        assertEquals(HeldRunLauncherTest.HEAD, ready.head());
        assertEquals(HeldIn.disk(HeldIn.NO_REPORT), ready.heldIn());
        assertEquals(0, asked);
        assertTrue(recorded.isEmpty());
        assertEquals("park", arm.lifecycle.getLast());
    }

    /** Its last word is missing, is about another commit, or came before a failure or from no gate at all. */
    @Test
    void aGateThatDidNotSayThatItsCheckpointIsTheBuildIsAFailure() {
        PublishEnd unread = PublishEnd.unread("TEST-killed");
        String isDone = done(HeldRunLauncherTest.HEAD);

        assertNotReady(killed(new GateArm("plain text"), unread));
        assertNotReady(killed(new GateArm(done("d".repeat(40))), unread));
        assertNotReady(killed(new GateArm(List.of(isDone)), unread));
        assertNotReady(killed(new GateArm(List.of(HeldRunLauncherTest.CHECKPOINT, isDone,
                "{\"event\":\"failed\",\"cause\":\"PUBLISHER_FAILED\",\"detail\":\"TEST\"}")), unread));
        assertNotReady(killed(new GateArm(isDone), PublishEnd.notStarted("TEST-quota")));
    }

    private void assertNotReady(GateArm arm) {
        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class,
                launched(FOR_THE_STORE, arm, HeldRunLauncherTest.CHECKPOINT));
        assertEquals("PUBLISHER_FAILED", failed.cause(), failed.detail());
    }

    /** An item has a limit of time for its agents, and a slow store must not use it up. */
    @Test
    void theTimeOfTheGateAndItsUploadIsNotTheAgents() {
        GateArm arm = new GateArm(STORED);
        arm.duringTheGate = GateSendsTheBuildTest::twoSeconds;
        long launched = System.nanoTime();

        long active = ready(arm, FOR_THE_STORE).activeWallSeconds();

        long untilTheGate = (arm.began - launched) / 1_000_000_000L + 1;
        assertTrue(active <= untilTheGate, active + " s, and the gate began within " + untilTheGate);
    }

    private static void twoSeconds() {
        try {
            Thread.sleep(2_000);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void aBuildWhoseLinkCannotBeMadeIsGatedWithoutOne() {
        linkFails = true;
        GateArm arm = new GateArm("plain text");

        assertEquals(HeldIn.disk(HeldIn.UNREADABLE), ready(arm, FOR_THE_STORE).heldIn());

        assertEquals(Map.of(), arm.given);
    }

    @Test
    void aBuildForTheDiskGetsNoLink() {
        GateArm arm = new GateArm("plain text");

        assertNull(ready(arm, FOR_THE_DISK).heldIn());

        assertEquals(Map.of(), arm.given);
        assertFalse(arm.wereScrubbed);
    }

    /** What the gate said may be cut short by the stop, so nothing is asked, recorded or parked. */
    @Test
    void aWorkerThatStopsDuringTheGateRecordsNothing() {
        GateArm arm = new GateArm(STORED);
        sizes = List.of(OptionalLong.of(4096));
        registry = new RunRegistry() {
            @Override public boolean isAbandoned(String runId) {
                return isAbandoned;
            }
        };
        arm.duringTheGate = () -> isAbandoned = true;

        assertThrows(WorkerStopped.class, () -> launched(FOR_THE_STORE, arm, HeldRunLauncherTest.CHECKPOINT));

        assertEquals(0, asked);
        assertFalse(arm.lifecycle.contains("park"));
    }
}
