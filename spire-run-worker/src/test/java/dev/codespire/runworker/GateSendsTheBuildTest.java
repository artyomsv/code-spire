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

    private static final String SECOND_GATE = "second gate";

    private static final String REFUSED =
            "{\"event\":\"gate_refused\",\"blocked\":[{\"path\":\"TEST-file\",\"kind\":\"MODIFIED\"}]}";

    /** The checkpoint first, then what the gate said about the store. */
    private final class GateArm extends HeldRunLauncherTest.HeldRuntime {
        private final List<String> prints;
        private PublishEnd end = PublishEnd.ended();
        private long began;
        private Map<String, String> given;
        private boolean wereScrubbed;
        private Runnable duringTheGate = () -> { };
        private List<String> secondPrints = List.of(HeldRunLauncherTest.CHECKPOINT);
        private PublishEnd secondEnd = PublishEnd.ended();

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

        @Override public PublishEnd gateAgain(RunHandle handle, Consumer<String> lines) {
            lifecycle.add(SECOND_GATE);
            secondPrints.forEach(lines);
            return secondEnd;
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

    /** What a gate said, and how its container ended after that. */
    private static GateArm lost(GateArm arm, PublishEnd end) {
        arm.end = end;
        return arm;
    }

    private static GateArm killed(GateArm arm) {
        return lost(arm, PublishEnd.unread("TEST-killed"));
    }

    /** A gate that was killed, and one whose log began anew during the upload: the disk is whole, so it is checked again. */
    @Test
    void aGateWhoseAnswerWasLostIsAnsweredByASecondOne() {
        assertTheSecondGateIsTheBuilds(killed(new GateArm("plain text")));
        assertTheSecondGateIsTheBuilds(lost(new GateArm(List.of("plain text", STORED)), PublishEnd.ended()));
    }

    /** The copy is not looked for: nobody knows how it ended. */
    private void assertTheSecondGateIsTheBuilds(GateArm arm) {
        arm.secondPrints = List.of("{\"event\":\"step_summary\",\"json\":\"{\\\"decisions\\\":[\\\"TEST-second\\\"]}\"}",
                HeldRunLauncherTest.CHECKPOINT);

        RunResult.RunWorkReady ready = ready(arm, FOR_THE_STORE);

        assertEquals(HeldRunLauncherTest.HEAD, ready.head());
        assertEquals(List.of("TEST-second"), ready.stepSummary().decisions());
        assertEquals(HeldIn.disk(HeldIn.NO_REPORT), ready.heldIn());
        assertEquals(0, asked);
        assertTrue(recorded.isEmpty());
        assertEquals(List.of("gate", SECOND_GATE, "park"), arm.lifecycle.subList(2, arm.lifecycle.size()));
    }

    @Test
    void whatTheFirstGateSaidAboutTheStoreIsTheReason() {
        GateArm arm = killed(new GateArm("{\"event\":\"store_failed\",\"cause\":\"access_denied\"}"));

        assertEquals(HeldIn.disk("access_denied"), ready(arm, FOR_THE_STORE).heldIn());
    }

    /** The checkpoint of the first gate counts for nothing then, and the run page has both reasons. */
    @Test
    void aSecondGateThatIsLostTooIsAFailure() {
        for (PublishEnd end : List.of(PublishEnd.unread("TEST-again"), PublishEnd.notStarted("TEST-again"))) {
            GateArm arm = killed(new GateArm("plain text"));
            arm.secondEnd = end;

            RunResult.RunFailed failed = assertNotReady(arm);

            assertTrue(failed.detail().contains("TEST-killed") && failed.detail().contains("TEST-again"), failed.detail());
        }
        GateArm silent = killed(new GateArm("plain text"));
        silent.secondPrints = List.of("plain text");
        assertNotReady(silent);
    }

    @Test
    void whatTheSecondGateRefusesIsRefused() {
        GateArm arm = killed(new GateArm("plain text"));
        arm.secondPrints = List.of(HeldRunLauncherTest.CHECKPOINT, REFUSED);

        assertTrue(assertInstanceOf(RunResult.RunFinished.class,
                launched(FOR_THE_STORE, arm, HeldRunLauncherTest.CHECKPOINT)).refused());
    }

    /** One that never ran would not run now either, and one that answered needs no other. */
    @Test
    void onlyALostAnswerIsAskedForAgain() {
        GateArm neverRan = lost(new GateArm("plain text"), PublishEnd.notStarted("TEST-quota"));
        assertNotReady(neverRan);
        GateArm hasNoBuild = new GateArm(List.of("{\"event\":\"nothing_to_publish\"}"));
        assertNotReady(hasNoBuild);

        assertFalse(neverRan.lifecycle.contains(SECOND_GATE));
        assertFalse(hasNoBuild.lifecycle.contains(SECOND_GATE));
    }

    /** A second gate would only say the same again, and hold the write credential for it. */
    @Test
    void aRefusalAndAFailureAreAnswersWithoutACheckpoint() {
        for (String says : List.of(REFUSED, "{\"event\":\"failed\",\"cause\":\"PUBLISHER_FAILED\",\"detail\":\"TEST-clone\"}")) {
            GateArm arm = new GateArm(List.of(says));

            launched(FOR_THE_STORE, arm, HeldRunLauncherTest.CHECKPOINT);

            assertTrue(arm.lifecycle.contains("gate"), says);
            assertFalse(arm.lifecycle.contains(SECOND_GATE), says);
        }
    }

    /** The second gate holds the write credential too. */
    @Test
    void aBuildThatWasStoppedDuringTheFirstGateGetsNoSecond() {
        GateArm arm = killed(new GateArm("plain text"));
        arm.duringTheGate = () -> {
            isRevoked = true;
            timesAsked = 1;
        };

        assertNotReady(arm);

        assertFalse(arm.lifecycle.contains(SECOND_GATE));
    }

    private RunResult.RunFailed assertNotReady(GateArm arm) {
        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class,
                launched(FOR_THE_STORE, arm, HeldRunLauncherTest.CHECKPOINT));
        assertEquals("PUBLISHER_FAILED", failed.cause(), failed.detail());
        return failed;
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

    /** Killed or not: what the gate said may be cut short by the stop, so nothing is asked, recorded or parked. */
    @Test
    void aWorkerThatStopsDuringTheGateRecordsNothing() {
        sizes = List.of(OptionalLong.of(4096));
        registry = new RunRegistry() {
            @Override public boolean isAbandoned(String runId) {
                return isAbandoned;
            }
        };
        for (GateArm arm : List.of(killed(new GateArm(STORED)), new GateArm(STORED))) {
            isAbandoned = false;
            arm.duringTheGate = () -> isAbandoned = true;

            assertThrows(WorkerStopped.class, () -> launched(FOR_THE_STORE, arm, HeldRunLauncherTest.CHECKPOINT));

            assertEquals(0, asked);
            assertFalse(arm.lifecycle.contains(SECOND_GATE));
            assertFalse(arm.lifecycle.contains("park"));
        }
    }
}
