package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.store.HeldIn;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

/** What the store itself says decides where a build is, and what a gate gets so that it can send one. */
class StoreConfirmationTest extends KeptWorkUploadsCase {

    @Test
    void aBuildThatTheStoreHasInTheSameSizeIsInTheStore() {
        sizes = List.of(OptionalLong.of(4096));

        assertEquals(HeldIn.store(FakeStoredBuilds.STORE), keep(new SendingRuntime(STORED)));

        assertEquals(List.of(4096L), recorded);
    }

    @Test
    void anObjectOfAnotherSizeLeavesTheBuildOnTheDisk() {
        sizes = List.of(OptionalLong.of(4095));

        assertEquals(HeldIn.disk(KeptWorkUploads.WRONG_SIZE), keep(new SendingRuntime(STORED)));

        assertTrue(recorded.isEmpty());
    }

    @Test
    void aStoreThatGivesNoAnswerIsAskedThreeTimesInAll() {
        sizes = Arrays.asList(null, null, OptionalLong.of(4096));
        assertEquals(HeldIn.store(FakeStoredBuilds.STORE), keep(new SendingRuntime(STORED)));

        asked = 0;
        recorded.clear();
        sizes = Arrays.asList(null, null, null, OptionalLong.of(4096));
        assertEquals(HeldIn.disk(KeptWorkUploads.NOT_CONFIRMED), keep(new SendingRuntime(STORED)));
        assertEquals(3, asked);
        assertTrue(recorded.isEmpty());
    }

    /** A build that was released meanwhile, for example. */
    @Test
    void aRowThatDoesNotWaitForTheAnswerKeepsTheBuildOnTheDisk() {
        sizes = List.of(OptionalLong.of(4096));
        isRowWaiting = false;

        assertEquals(HeldIn.disk(KeptWorkUploads.NOT_CONFIRMED), keep(new SendingRuntime(STORED)));
    }

    /** The question can be interrupted, so what it answered says nothing once the worker stops. */
    @Test
    void aWorkerThatStopsWhileItAsksRecordsNothing() {
        sizes = List.of(OptionalLong.of(4096));
        stopsWhileAsking = true;

        assertThrows(WorkerStopped.class, () -> keep(new SendingRuntime(STORED)));

        assertTrue(recorded.isEmpty());
    }

    private Map<String, String> forGate(StoreReport seen) {
        return uploads.forGate(new KeptWorkUploads.Gate(RUN, Duration.ofMinutes(16)), seen);
    }

    @Test
    void aGateGetsTheLinkForAsLongAsItMayRunAndItIsScrubbedFirst() {
        StoreReport seen = new StoreReport();

        Map<String, String> given = forGate(seen);

        assertEquals(Map.of("SPIRE_STORE_PUT_URL", LINK, "SPIRE_STORE_KEY", DATA_KEY, "SPIRE_STORE_RUN", RUN), given);
        assertEquals(Duration.ofMinutes(16), linkLife);
        String logged = LiveSecrets.clean("env " + given);
        assertFalse(logged.contains(SIGNATURE), logged);
        assertFalse(logged.contains(DATA_KEY), logged);
        assertTrue(seen.isLinkGiven());
    }

    /** Its gate had the link, so no second container sends the build, and its silence is what the ready says. */
    @Test
    void aGateThatHadTheLinkAndSaidNothingIsNoReport() {
        SendingRuntime arm = new SendingRuntime(STORED);
        StoreReport seen = new StoreReport();
        forGate(seen);
        seen.accept(PROVED);

        assertEquals(HeldIn.disk(HeldIn.NO_REPORT), uploads.keep(arm, kept(seen)));

        assertNull(arm.environment);
    }

    @Test
    void aGateGetsNothingWhenNoLinkCanBeMadeAndTheReadySaysWhy() {
        linkFails = true;
        StoreReport failed = new StoreReport();
        assertEquals(Map.of(), forGate(failed));
        isNamed = false;
        StoreReport unknown = new StoreReport();
        assertEquals(Map.of(), forGate(unknown));

        assertEquals(Optional.of(HeldIn.UNREADABLE), failed.failure());
        assertEquals(Optional.of(HeldIn.UNREADABLE), unknown.failure());
        assertFalse(LiveSecrets.holds(RUN + LiveSecrets.STORE));
    }
}
