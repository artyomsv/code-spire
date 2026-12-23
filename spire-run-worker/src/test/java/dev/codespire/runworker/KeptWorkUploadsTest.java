package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.store.HeldIn;
import dev.codespire.contract.store.SealedBuildStore;
import dev.codespire.objectstore.SignedLink;
import dev.codespire.runtime.RunHandle;
import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** When a finished build is sent to its build store, and what the ready says when it was not. */
class KeptWorkUploadsTest {
    private static final String RUN = HeldRunLauncherTest.COMMAND.runId();
    private static final String SIGNATURE = "TESTSIGNATURE0123456789abcdef";
    private static final String LINK = "https://store.example.test/TEST/object?X-Amz-Signature=" + SIGNATURE;
    private static final String DATA_KEY = "TEST-data-key-0123456789";

    private static final String BUNDLE = "e".repeat(64);
    private static final String PROVED =
            "{\"event\":\"store_bundle\",\"head\":\"" + HeldBuildFixture.HEAD + "\",\"sha256\":\"" + BUNDLE + "\"}";
    private static final RunCommand.ExecuteWorkRun FOR_THE_DISK = HeldRunLauncherTest.COMMAND.allowingEmpty();
    private static final RunCommand.ExecuteWorkRun FOR_THE_STORE =
            FOR_THE_DISK.withStore(new SealedBuildStore(FakeStoredBuilds.STORE, 1, "TEST-ciphertext"));

    private final HeldRunLauncherTest.HeldRuntime silent = new HeldRunLauncherTest.HeldRuntime();
    private final KeptWorkUploads uploads = new KeptWorkUploads();

    private boolean isNamed = true;
    private boolean linkFails;

    /** An arm that has a container for the upload. */
    private static class SendingRuntime extends HeldRunLauncherTest.HeldRuntime {
        Map<String, String> environment;
        String says;
        boolean isBroken;

        SendingRuntime(String says) {
            this.says = says;
        }

        @Override public boolean storeKeptWork(RunHandle handle, Map<String, String> given, Consumer<String> lines) {
            environment = given;
            lifecycle.add("send");
            if (isBroken) {
                throw new IllegalStateException("TEST daemon refused " + given.get("SPIRE_STORE_PUT_URL"));
            }
            lines.accept(says);
            return true;
        }

        @Override public void park(RunHandle handle) {
            lifecycle.add("park");
        }
    }

    @BeforeEach
    void wire() {
        uploads.objects = new HeldObjects() {
            @Override Optional<HeldObject> find(String runId) {
                return isNamed ? Optional.of(new HeldObject(runId, FakeStoredBuilds.STORE, "TEST-object", DATA_KEY))
                        : Optional.empty();
            }
        };
        uploads.calls = new BuildStoreCalls() {
            @Override SignedLink writeLink(UUID storeId, String name, Duration life) {
                if (linkFails) {
                    throw new IllegalStateException("TEST no such store");
                }
                return new SignedLink(URI.create(LINK), Instant.now().plus(life));
            }
        };
    }

    @AfterEach
    void forget() {
        LiveSecrets.forget(RUN);
    }

    private HeldIn keep(HeldRunLauncherTest.HeldRuntime arm) {
        return keep(arm, PROVED);
    }

    /** @param said a line of the unit's own containers */
    private HeldIn keep(HeldRunLauncherTest.HeldRuntime arm, String said) {
        StoreReport seen = new StoreReport();
        seen.accept(said);
        return uploads.keep(arm, new KeptWorkUploads.Kept(new RunHandle(RUN, "TEST-unit"), ready(), seen));
    }

    private static RunResult.RunWorkReady ready() {
        return HeldBuildFixture.ready(HeldRunLauncherTest.COMMAND);
    }

    @Test
    void anArmThatSendsNothingKeepsTheBuildOnTheDisk() {
        assertEquals(HeldIn.disk(HeldIn.NOT_SUPPORTED), keep(silent));
        assertFalse(LiveSecrets.holds(RUN + LiveSecrets.STORE), "no container was told them");
    }

    @Test
    void theContainerGetsTheLinkAndTheKeyOfThisBuild() {
        SendingRuntime arm = new SendingRuntime("{\"event\":\"stored\",\"bytes\":4096}");

        keep(arm);

        assertEquals(LINK, arm.environment.get("SPIRE_STORE_PUT_URL"));
        assertEquals(DATA_KEY, arm.environment.get("SPIRE_STORE_KEY"));
        assertEquals(RUN, arm.environment.get("SPIRE_STORE_RUN"));
        assertEquals(BUNDLE, arm.environment.get("SPIRE_STORE_BUNDLE"));
        assertEquals(5, arm.environment.size(), "and nothing else");
    }

    @Test
    void theLinkAndTheKeyAreScrubbedFromTheLogUntilTheRunIsForgotten() {
        keep(new SendingRuntime("{\"event\":\"stored\",\"bytes\":4096}"));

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
                keep(new SendingRuntime("{\"event\":\"stored\",\"bytes\":4096}")));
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

    /** Whether the item is stopped while its build runs: the first question, at the start of the unit, is before that. */
    private boolean isRevoked;
    private int timesAsked;

    private RunResult launched(RunCommand.ExecuteWorkRun command, SendingRuntime arm, String checkpoint) {
        HeldRunLauncherTest build = new HeldRunLauncherTest();
        build.fixture();
        arm.publisherLines = List.of(checkpoint, PROVED.replace(HeldBuildFixture.HEAD, HeldRunLauncherTest.HEAD));
        build.launcher.runtime = arm;
        WorkRunWorker worker = new WorkRunWorker();
        worker.runtime = arm;
        worker.uploads = uploads;
        worker.registry = new RunRegistry();
        worker.claims = new RunClaimStore() {
            @Override public boolean taken(String id, String slot) {
                return false;
            }
        };
        worker.store = new WorkRunStore() {
            @Override public boolean revoked(RunCommand.ExecuteWorkRun execution) {
                return isRevoked && timesAsked++ > 0;
            }

            @Override public void recordUnit(String id, String unitId) { }
        };
        worker.leases = new WorkspaceLeases() {
            @Override public void recordUnit(String id, String unitId) { }
        };
        worker.results = new RunResultReporter() {
            @Override public boolean report(RunResult result) {
                return true;
            }
        };
        try {
            return build.launcher.launchHeld(command, new HeldBuildObserver(worker, command), unit -> { });
        } finally {
            build.threads();
        }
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
