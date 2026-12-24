package dev.codespire.runtime.docker;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.InspectContainerResponse;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RuntimeCallFailedException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** The upload of a finished build to a build store, and the removal of its unit, on a real daemon. */
class DockerKeptWorkIT {
    private static final String LINK = "https://store.example.test/TEST-put-link";

    private final StoredUnits units = new StoredUnits();
    private final List<String> lines = new ArrayList<>();

    @AfterEach
    void clear() {
        units.clearAll();
    }

    private boolean upload(RunHandle run, String script) {
        return units.runtime.storeKeptWork(run, Map.of("TEST_SCRIPT", script, "SPIRE_STORE_PUT_URL", LINK), lines::add);
    }

    @Test
    void anUploadReadsTheBundleAndHasNoCredentialOfTheForge() {
        RunHandle run = units.finished("upload");

        assertTrue(upload(run, "cat /handoff/result; touch /handoff/probe 2>/dev/null && echo TEST-written; env"));

        assertTrue(lines.contains("TEST-bundle"), lines.toString());
        assertFalse(lines.contains("TEST-written"), "the handoff is read-only");
        assertTrue(lines.contains("SPIRE_STORE_PUT_URL=" + LINK), lines.toString());
        assertTrue(lines.contains("SPIRE_HANDOFF_DIR=/handoff"), lines.toString());
        assertTrue(lines.contains("SPIRE_STORE_BUDGET_SECONDS=600"), lines.toString());
        assertFalse(lines.toString().contains(StoredUnits.FORGE_SECRET), "the environment of the first publisher was copied");
        assertTrue(units.byRole(run.runId(), DockerKeptWork.UPLOAD).isEmpty(), "it has a link and a key, so it must go");
    }

    @Test
    void anUploadThatFailsIsRemovedToo() {
        RunHandle run = units.finished("upload-fails");

        assertTrue(upload(run, "echo TEST-failed; exit 1"));

        assertEquals(List.of("TEST-failed"), lines);
        assertTrue(units.byRole(run.runId(), DockerKeptWork.UPLOAD).isEmpty());
        assertTrue(units.runtime.isWholeOnDisk(run));
    }

    /** One resource without the hold would refuse every later publication and removal of the build. */
    @Test
    void anUploadCarriesTheHoldAndACancelStopsIt() throws Exception {
        RunHandle run = units.finished("upload-cancel");
        CompletableFuture<Boolean> sending = CompletableFuture.supplyAsync(() -> upload(run, "sleep 120"));
        StoredUnits.until(() -> units.isRunning(run.runId(), DockerKeptWork.UPLOAD));

        InspectContainerResponse upload = units.byRole(run.runId(), DockerKeptWork.UPLOAD).orElseThrow();
        assertEquals(StoredUnits.KEY.value(), upload.getConfig().getLabels().get(DockerRunRuntime.PUBLICATION_HOLD_LABEL));
        assertTrue(units.runtime.hasLiveProcess(run));
        InspectContainerResponse agent = units.byRole(run.runId(), DockerRunRuntime.AGENT).orElseThrow();
        assertFalse(Arrays.toString(agent.getConfig().getEnv()).contains(LINK));
        units.runtime.cancel(run);

        assertTrue(sending.get(30, TimeUnit.SECONDS));
        assertTrue(units.byRole(run.runId(), DockerKeptWork.UPLOAD).isEmpty());
    }

    @Test
    void aBuildThatStillRunsIsNotSent() {
        RunHandle run = units.started("upload-early", "sleep 60");

        assertThrows(IllegalStateException.class, () -> upload(run, "true"));

        assertTrue(units.byRole(run.runId(), DockerKeptWork.UPLOAD).isEmpty());
    }

    /** The container has a link and a key, so an operator must hear of it. The text of a client is not for a log. */
    @Test
    void anUploadThatIsNotRemovedIsSaidWithoutTheTextOfTheRefusal() {
        RunHandle run = units.finished("upload-stays");
        DockerKeptWork refused = new DockerKeptWork(units.runtime, withoutRemovals(), null);
        List<LogRecord> said = new ArrayList<>();
        Handler listener = listenerTo(said);
        Logger log = Logger.getLogger(DockerKeptWork.class.getName());
        log.addHandler(listener);
        try {
            assertTrue(refused.store(run, Map.of("TEST_SCRIPT", "true"), lines::add));
        } finally {
            log.removeHandler(listener);
        }

        assertEquals(1, said.size());
        assertNotNull(said.getFirst().getThrown(), "its stack says where it was refused");
        String shown = said.getFirst().getMessage() + said.getFirst().getThrown();
        assertFalse(shown.contains("TEST-text"), shown);
        assertTrue(shown.contains(IllegalStateException.class.getName()), shown);
        assertTrue(units.byRole(run.runId(), DockerKeptWork.UPLOAD).isPresent());
    }

    private DockerClient withoutRemovals() {
        return (DockerClient) Proxy.newProxyInstance(DockerClient.class.getClassLoader(), new Class<?>[] {DockerClient.class},
                (proxy, method, arguments) -> {
                    if (method.getName().equals("removeContainerCmd")) {
                        throw new IllegalStateException("TEST-text of a client");
                    }
                    return method.invoke(units.runtime.client(), arguments);
                });
    }

    private static Handler listenerTo(List<LogRecord> said) {
        return new Handler() {
            @Override public void publish(LogRecord entry) {
                said.add(entry);
            }

            @Override public void flush() {
                // Nothing is buffered.
            }

            @Override public void close() {
                // Nothing is open.
            }
        };
    }

    /** What a worker leaves that dies during an upload. */
    @Test
    void anEndedUploadThatWasLeftIsReplaced() {
        RunHandle run = units.finished("upload-left");
        units.runtime.client().createContainerCmd(StoredUnits.ALPINE)
                .withName(DockerRunRuntime.volumeName(run.runId(), "store")).withCmd("true")
                .withLabels(Map.of(DockerRunRuntime.RUN_ID_LABEL, run.runId(), DockerRunRuntime.ROLE_LABEL, DockerKeptWork.UPLOAD,
                        DockerRunRuntime.PUBLICATION_HOLD_LABEL, StoredUnits.KEY.value())).exec();

        assertTrue(upload(run, "echo TEST-sent"));

        assertEquals(List.of("TEST-sent"), lines);
    }

    @Test
    void aRemovalLeavesNothingAndMayBeRepeated() {
        RunHandle run = units.finished("drop");

        assertTrue(units.runtime.dropKeptWork(run, StoredUnits.KEY));

        assertEquals(0, units.left(run.runId()));
        assertTrue(units.runtime.dropKeptWork(run, StoredUnits.KEY), "a worker that died before it wrote this down asks again");
        assertDoesNotThrow(() -> units.runtime.destroyHeld(run, StoredUnits.KEY));
        assertFalse(units.runtime.publicationHeld(run));
    }

    @Test
    void aRemovalThatWasCutIsFinished() {
        RunHandle run = units.finished("drop-cut");
        units.removeContainers(run.runId());

        assertTrue(units.runtime.dropKeptWork(run, StoredUnits.KEY));

        assertEquals(0, units.left(run.runId()));
    }

    @Test
    void theUnitOfAnotherBindingStays() {
        RunHandle run = units.finished("drop-other");
        int all = units.left(run.runId());

        assertThrows(IllegalStateException.class, () -> units.runtime.dropKeptWork(run, StoredUnits.OTHER));

        assertEquals(all, units.left(run.runId()));
    }

    @Test
    void aUnitWithoutItsAgentIsNotWholeAndANextBuildCanStillStartFromIt() {
        RunHandle run = units.finished("no-agent");
        assertTrue(units.runtime.isWholeOnDisk(run));

        units.removeRole(run.runId(), DockerRunRuntime.AGENT);

        assertFalse(units.runtime.isWholeOnDisk(run));
        assertTrue(units.runtime.checkpointReadable(run));
    }

    @Test
    void aUnitWithoutItsPublisherIsNotWhole() {
        RunHandle run = units.finished("no-publisher");

        units.removeRole(run.runId(), DockerRunRuntime.PUBLISHER);

        assertFalse(units.runtime.isWholeOnDisk(run));
        assertTrue(units.runtime.checkpointReadable(run));
    }

    /** Docker refuses to remove a volume that a container names, so a stand-in names one that is not there. */
    @Test
    void aUnitWithoutItsHandoffIsNotWhole() {
        RunHandle run = units.finished("no-handoff");
        InspectContainerResponse publisher = units.byRole(run.runId(), DockerRunRuntime.PUBLISHER).orElseThrow();
        DockerKeptWork gone = new DockerKeptWork(units.runtime, withoutVolumes(), null);

        assertFalse(gone.isWhole(run));
        assertFalse(gone.isCheckpointHere(run));
        assertEquals("exited", publisher.getState().getStatus());
    }

    private DockerClient withoutVolumes() {
        return client((method, arguments) -> {
            if (method.equals("inspectVolumeCmd")) {
                return units.runtime.client().inspectVolumeCmd("TEST-no-such-volume");
            }
            return units.runtime.client().inspectContainerCmd((String) arguments[0]);
        });
    }

    /** The two answers of a daemon: "no such thing" is one, and silence is none. */
    @Test
    void aSilentDaemonHasNotSaidThatTheWorkIsGone() {
        RunHandle run = units.finished("silent");
        DockerKeptWork silent = new DockerKeptWork(units.runtime, client((method, arguments) -> {
            throw new IllegalStateException("TEST the daemon gives no answer");
        }), null);

        assertThrows(RuntimeCallFailedException.class, () -> silent.isWhole(run));
        assertThrows(RuntimeCallFailedException.class, () -> silent.isCheckpointHere(run));
    }

    private interface Answer {
        Object to(String method, Object[] arguments);
    }

    private static DockerClient client(Answer answer) {
        return (DockerClient) Proxy.newProxyInstance(DockerClient.class.getClassLoader(), new Class<?>[] {DockerClient.class},
                (proxy, method, arguments) -> answer.to(method.getName(), arguments));
    }
}
