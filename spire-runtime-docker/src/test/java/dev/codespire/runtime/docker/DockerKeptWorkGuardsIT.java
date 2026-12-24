package dev.codespire.runtime.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.HostConfig;
import dev.codespire.runtime.RunHandle;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** What the upload and the removal of a finished build refuse, and what they leave when they are cut, on a real daemon. */
class DockerKeptWorkGuardsIT {
    private final StoredUnits units = new StoredUnits();
    private final List<String> foreign = new ArrayList<>();
    private String network;

    @AfterEach
    void clear() {
        foreign.forEach(id -> units.runtime.client().removeContainerCmd(id).withForce(true).exec());
        if (network != null) {
            units.runtime.client().removeNetworkCmd(network).exec();
        }
        units.clearAll();
    }

    private boolean upload(RunHandle run, String script) {
        return units.runtime.storeKeptWork(run, Map.of("TEST_SCRIPT", script), line -> { });
    }

    private boolean hasNoUpload(RunHandle run) {
        return units.byRole(run.runId(), DockerKeptWork.UPLOAD).isEmpty();
    }

    /** Its last bundle may not be there yet. */
    @Test
    void aBuildWhosePublisherStillWorksIsNotSent() throws Exception {
        RunHandle run = units.started("guard-publisher", "true", "sleep 60");
        StoredUnits.until(() -> !units.isRunning(run.runId(), DockerRunRuntime.AGENT));

        assertThrows(IllegalStateException.class, () -> upload(run, "true"));

        assertTrue(hasNoUpload(run));
    }

    /** It belongs to another worker, which reads its end. */
    @Test
    void anUploadAtWorkIsNotReplaced() {
        RunHandle run = units.finished("guard-upload");
        String other = units.runtime.client().createContainerCmd(StoredUnits.ALPINE)
                .withName(DockerRunRuntime.volumeName(run.runId(), "store")).withCmd("sleep", "60")
                .withLabels(Map.of(DockerRunRuntime.RUN_ID_LABEL, run.runId(), DockerRunRuntime.ROLE_LABEL, DockerKeptWork.UPLOAD,
                        DockerRunRuntime.PUBLICATION_HOLD_LABEL, StoredUnits.KEY.value())).exec().getId();
        units.runtime.client().startContainerCmd(other).exec();

        assertThrows(IllegalStateException.class, () -> upload(run, "true"));

        assertTrue(units.isRunning(run.runId(), DockerKeptWork.UPLOAD));
        assertEquals(other, units.byRole(run.runId(), DockerKeptWork.UPLOAD).orElseThrow().getId());
    }

    /** It has ended, and its name is all that it shares with an upload of this build. */
    @Test
    void aForeignContainerWithTheNameOfTheUploadStays() {
        RunHandle run = units.finished("guard-foreign");
        String other = units.runtime.client().createContainerCmd(StoredUnits.ALPINE)
                .withName(DockerRunRuntime.volumeName(run.runId(), "store")).withCmd("true")
                .withLabels(Map.of(DockerRunRuntime.RUN_ID_LABEL, run.runId(), DockerRunRuntime.ROLE_LABEL, DockerKeptWork.UPLOAD,
                        DockerRunRuntime.PUBLICATION_HOLD_LABEL, StoredUnits.OTHER.value())).exec().getId();
        foreign.add(other);

        assertThrows(IllegalStateException.class, () -> upload(run, "true"));

        assertEquals(other, units.byRole(run.runId(), DockerKeptWork.UPLOAD).orElseThrow().getId());
    }

    @Test
    void aBuildThatNobodyHoldsIsNotSent() {
        RunHandle run = units.runtime.create(units.unit("guard-unheld", "true", "true"));
        units.runtime.salvage(run);

        assertThrows(IllegalStateException.class, () -> upload(run, "true"));

        assertTrue(hasNoUpload(run));
    }

    /** A stop of the worker cuts the wait. The container has a link and a key, and the caller must still see the stop. */
    @Test
    void anUploadThatIsCutByAStopHasTheBoundsOfAPublisherAndIsRemoved() throws Exception {
        RunHandle run = units.finished("guard-stop");
        AtomicBoolean isStopSeen = new AtomicBoolean();
        Thread sending = Thread.ofPlatform().start(() -> {
            upload(run, "sleep 120");
            isStopSeen.set(Thread.currentThread().isInterrupted());
        });
        StoredUnits.until(() -> units.isRunning(run.runId(), DockerKeptWork.UPLOAD));
        assertIsBounded(units.byRole(run.runId(), DockerKeptWork.UPLOAD).orElseThrow().getHostConfig());

        sending.interrupt();
        sending.join(30_000);

        assertFalse(sending.isAlive());
        assertTrue(hasNoUpload(run));
        assertTrue(isStopSeen.get());
    }

    private static void assertIsBounded(HostConfig host) {
        assertEquals(List.of(Capability.ALL), List.of(host.getCapDrop()));
        assertEquals(List.of("no-new-privileges"), host.getSecurityOpts());
        assertEquals(64L << 20, host.getMemory());
        assertEquals(500_000_000L, host.getNanoCPUs());
        assertEquals(DockerRunRuntime.PIDS_LIMIT, host.getPidsLimit());
    }

    /** The caller writes the removal down when this returns, and then nobody would remove the rest. */
    @Test
    void aVolumeThatTheDaemonKeepsIsNoRemoval() {
        RunHandle run = units.finished("guard-refused");
        String handoff = DockerRunRuntime.volumeName(run.runId(), "handoff");
        foreign.add(units.runtime.client().createContainerCmd(StoredUnits.ALPINE).withCmd("true")
                .withHostConfig(HostConfig.newHostConfig().withBinds(Bind.parse(handoff + ":/handoff"))).exec().getId());

        assertThrows(RuntimeException.class, () -> units.runtime.destroyHeld(run, StoredUnits.KEY));
        assertThrows(RuntimeException.class, () -> units.runtime.dropKeptWork(run, StoredUnits.KEY));

        assertTrue(units.runtime.publicationHeld(run), "what is left still carries the hold");
    }

    @Test
    void aNetworkOfTheBuildGoesToo() {
        RunHandle run = units.finished("guard-network");
        network = units.runtime.client().createNetworkCmd().withName(DockerRunRuntime.volumeName(run.runId(), "TEST-net"))
                .withLabels(Map.of(DockerRunRuntime.RUN_ID_LABEL, run.runId(),
                        DockerRunRuntime.PUBLICATION_HOLD_LABEL, StoredUnits.KEY.value())).exec().getId();

        assertTrue(units.runtime.dropKeptWork(run, StoredUnits.KEY));

        network = null;
        assertFalse(units.runtime.publicationHeld(run));
    }

    /** Between the list and the look at it, which is an answer and no silence. */
    @Test
    void aContainerThatGoesMeanwhileMeansNotWhole() {
        RunHandle run = units.finished("guard-meanwhile");
        DockerClient gone = (DockerClient) Proxy.newProxyInstance(DockerClient.class.getClassLoader(),
                new Class<?>[] {DockerClient.class}, (proxy, method, arguments) ->
                        units.runtime.client().inspectContainerCmd("TEST-no-such-container"));

        assertFalse(new DockerKeptWork(units.runtime, gone, null).isWhole(run));
    }
}
