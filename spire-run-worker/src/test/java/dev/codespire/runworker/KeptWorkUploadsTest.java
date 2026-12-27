package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.runtime.RunHandle;
import java.util.Map;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** When a finished build is sent to its build store, and what the ready says when it was not. */
class KeptWorkUploadsTest extends KeptWorkUploadsCase {

    @Test
    void anArmThatSendsNothingKeepsTheBuildOnTheDisk() {
        assertEquals(HeldIn.disk(HeldIn.NOT_SUPPORTED), keep(silent));
        assertFalse(LiveSecrets.holds(RUN + LiveSecrets.STORE), "no container was told them");
    }

    @Test
    void theContainerGetsTheLinkAndTheKeyOfThisBuild() {
        SendingRuntime arm = new SendingRuntime(STORED);

        keep(arm);

        assertEquals(LINK, arm.environment.get("SPIRE_STORE_PUT_URL"));
        assertEquals(DATA_KEY, arm.environment.get("SPIRE_STORE_KEY"));
        assertEquals(RUN, arm.environment.get("SPIRE_STORE_RUN"));
        assertEquals(BUNDLE, arm.environment.get("SPIRE_STORE_BUNDLE"));
        assertEquals(5, arm.environment.size(), "and nothing else");
    }

    /** Its container must reach the store as every other one of this worker does, and nothing there replaces what it is told. */
    @Test
    void theContainerGetsTheCompanysProxyAndNotItsWordForTheLink() {
        deployment = Map.of("HTTPS_PROXY", "http://proxy.example.test:3128", "SPIRE_STORE_KEY", "TEST-other");
        SendingRuntime arm = new SendingRuntime(STORED);

        keep(arm);

        assertEquals("http://proxy.example.test:3128", arm.environment.get("HTTPS_PROXY"));
        assertEquals(DATA_KEY, arm.environment.get("SPIRE_STORE_KEY"));
    }

    /** The stop cut the wait for the upload, so nobody knows its end: the next worker finds the build as it is. */
    @Test
    void aWorkerThatStopsDuringAnUploadSaysNothingAboutIt() {
        SendingRuntime arm = new SendingRuntime(STORED) {
            @Override public boolean storeKeptWork(RunHandle handle, Map<String, String> given, Consumer<String> lines) {
                isAbandoned = true;
                return super.storeKeptWork(handle, given, lines);
            }
        };

        assertThrows(WorkerStopped.class, () -> keep(arm));

        assertEquals(0, asked);
    }

    @Test
    void theLinkAndTheKeyAreScrubbedFromTheLogUntilTheRunIsForgotten() {
        keep(new SendingRuntime(STORED));

        String logged = LiveSecrets.clean("sent " + LINK + " with " + DATA_KEY);

        assertFalse(logged.contains(SIGNATURE), logged);
        assertFalse(logged.contains(DATA_KEY), logged);
        LiveSecrets.forget(RUN);
        assertFalse(LiveSecrets.holds(RUN + LiveSecrets.STORE));
    }

    /** The container's word is no proof: only the store's own answer makes the object count. */
    @Test
    void anUploadThatNobodyConfirmedLeavesTheBuildOnTheDisk() {
        assertEquals(HeldIn.disk(KeptWorkUploads.NOT_CONFIRMED),
                keep(new SendingRuntime(STORED)));
        assertEquals(1, asked, "the store said that it has no such object");
        assertTrue(recorded.isEmpty());
    }

    @Test
    void theCauseOfAFailedUploadIsKept() {
        assertEquals(HeldIn.disk("access_denied"),
                keep(new SendingRuntime("{\"event\":\"store_failed\",\"cause\":\"access_denied\"}")));
    }

    @Test
    void aContainerThatSaysNothingIsNoReport() {
        assertEquals(HeldIn.disk(HeldIn.NO_REPORT), keep(new SendingRuntime("plain text")));
    }

    @Test
    void anArmThatThrowsDoesNotFailTheBuild() {
        SendingRuntime arm = new SendingRuntime("");
        arm.isBroken = true;

        assertEquals(HeldIn.disk(HeldIn.NO_REPORT), keep(arm));
    }

    @Test
    void aLinkThatCannotBeMadeDoesNotFailTheBuild() {
        linkFails = true;

        assertEquals(HeldIn.disk(HeldIn.NO_REPORT), keep(new SendingRuntime("")));
    }

    @Test
    void aStoreThatTheClaimDidNotKnowIsSaid() {
        isNamed = false;

        assertEquals(HeldIn.disk(HeldIn.UNREADABLE), keep(silent));
    }

    /** On the cluster arm the gate's own pod sends the build and reports it. */
    @Test
    void whatTheUnitAlreadyReportedIsNotDoneAgain() {
        SendingRuntime arm = new SendingRuntime("");

        HeldIn place = keep(arm, "{\"event\":\"store_failed\",\"cause\":\"unreachable\"}");

        assertEquals(HeldIn.disk("unreachable"), place);
        assertNull(arm.environment);
    }

    /** The bundle would be the only copy of the build, so one that nobody proved, or proved for another commit, stays. */
    @Test
    void aBundleThatTheGateDidNotProveIsNotSent() {
        SendingRuntime arm = new SendingRuntime("");

        assertEquals(HeldIn.disk(KeptWorkUploads.NOT_PROVED), keep(arm, "plain text"));
        assertEquals(HeldIn.disk(KeptWorkUploads.NOT_PROVED), keep(arm, PROVED.replace(HeldBuildFixture.HEAD, "d".repeat(40))));
        assertEquals(HeldIn.disk(KeptWorkUploads.NOT_PROVED), keep(arm, PROVED.replace(BUNDLE, "TEST-no-digest")));

        assertNull(arm.environment);
    }

    /** Parking removes what the upload reads on some arms, so the order is part of the contract. */
    @Test
    void aBuildIsSentBeforeItIsParked() {
        SendingRuntime arm = new SendingRuntime("{\"event\":\"store_failed\",\"cause\":\"unreachable\"}");

        RunResult.RunWorkReady ready = (RunResult.RunWorkReady) launched(FOR_THE_STORE, arm, HeldRunLauncherTest.CHECKPOINT);

        assertEquals(HeldIn.disk("unreachable"), ready.heldIn());
        assertTrue(arm.lifecycle.indexOf("send") > 0);
        assertTrue(arm.lifecycle.indexOf("send") < arm.lifecycle.indexOf("park"), arm.lifecycle.toString());
    }

    @Test
    void aBuildWithoutAStoreIsNotSent() {
        SendingRuntime arm = new SendingRuntime("");

        RunResult.RunWorkReady ready = (RunResult.RunWorkReady) launched(FOR_THE_DISK, arm, HeldRunLauncherTest.CHECKPOINT);

        assertNull(ready.heldIn());
        assertFalse(arm.lifecycle.contains("send"));
    }

    @Test
    void aBuildThatMayNoLongerBePublishedIsNotSent() {
        SendingRuntime arm = new SendingRuntime("");
        isRevoked = true;

        launched(FOR_THE_STORE, arm, HeldRunLauncherTest.CHECKPOINT);

        assertFalse(arm.lifecycle.contains("send"));
    }

    @Test
    void anEmptyBuildHasNothingToSend() {
        SendingRuntime arm = new SendingRuntime("");

        launched(FOR_THE_STORE, arm, HeldRunLauncherTest.EMPTY_CHECKPOINT);

        assertFalse(arm.lifecycle.contains("send"));
    }
}
