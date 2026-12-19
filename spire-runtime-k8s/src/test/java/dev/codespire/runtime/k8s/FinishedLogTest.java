package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** {@link FinishedLog} against the fabric8 mock API server: the publisher's log, a gone pod and a failed read. */
@EnableKubernetesMockClient(crud = true)
class FinishedLogTest {

    private static final String LOG = "{\"event\":\"artifact\",\"text\":\"TEST-findings\"}\n";

    KubernetesClient client;

    KubernetesMockServer server;

    private Optional<String> read(String runId) {
        return new MockUnits(client).runtime().readLog(MockUnits.handle(runId), LogChannel.PUBLISHER);
    }

    /** Answers the publisher's log read the same way with or without the cap, so each test answers for its own rule. */
    private void answer(String runId, int code, Object body) {
        String path = "/api/v1/namespaces/" + NAMESPACE + "/pods/" + UnitNames.unitPod(runId)
                + "/log?pretty=false&container=" + UnitPod.PUBLISHER;
        for (String read : List.of(path, path + "&limitBytes=" + FinishedLog.MAX_LOG_BYTES)) {
            server.expect().get().withPath(read).andReturn(code, body).always();
        }
    }

    @Test
    void thePublishersLogIsReadWhole() {
        String runId = "TEST-run-reread";
        answer(runId, 200, LOG);

        assertEquals(Optional.of(LOG), read(runId));
    }

    /** A byte limit keeps the start of a log, and a late publisher's last lines are its answer. */
    @Test
    void aLatePublishersLogThatReachesItsBoundIsRefusedAndAShorterOneIsRead() {
        LatePod.Target gate = new LatePod.Target("TEST-run-late", LatePublisher.GATE);
        String path = "/api/v1/namespaces/" + NAMESPACE + "/pods/" + gate.podName() + "/log?pretty=false&container="
                + PublisherPod.PUBLISHER + "&limitBytes=";
        server.expect().get().withPath(path + LOG.length()).andReturn(200, LOG).always();
        server.expect().get().withPath(path + (LOG.length() + 1)).andReturn(200, LOG).always();

        RuntimeCallFailedException cut = assertThrows(RuntimeCallFailedException.class,
                () -> new FinishedLog(client, NAMESPACE, LOG.length()).readLate(gate));
        assertTrue(cut.getMessage().contains("its last lines may be missing"), cut.getMessage());
        assertEquals(Optional.of(LOG), new FinishedLog(client, NAMESPACE, LOG.length() + 1).readLate(gate));
    }

    @Test
    void aGonePodHasNoLog() {
        String runId = "TEST-run-reread-gone";
        answer(runId, 404, new StatusBuilder().withCode(404).withReason("NotFound").build());

        assertEquals(Optional.empty(), read(runId));
    }

    @Test
    void anApiFailureIsNamedByCodeAndReasonOnly() {
        String runId = "TEST-run-reread-fault";
        answer(runId, 500, new StatusBuilder().withCode(500).withReason("InternalError")
                .withMessage("TEST-detail from https://TEST-api.example").build());

        RuntimeCallFailedException failed = assertThrows(RuntimeCallFailedException.class, () -> read(runId));

        assertFalse(failed.getMessage().contains("TEST-api.example"), failed.getMessage());
    }
}
