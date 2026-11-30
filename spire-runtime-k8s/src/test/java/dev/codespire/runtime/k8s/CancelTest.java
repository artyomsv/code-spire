package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.client.KubernetesClient;
import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static dev.codespire.runtime.k8s.MockUnits.failureOf;
import static dev.codespire.runtime.k8s.MockUnits.handle;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code cancel} against the fabric8 mock API server ({@link MockUnits}): what it stops, and what it leaves. */
@EnableKubernetesMockClient(crud = true)
class CancelTest {

    KubernetesClient client;

    KubernetesMockServer server;

    private MockUnits units;

    @BeforeEach
    void units() {
        units = new MockUnits(client);
    }

    @Test
    void cancelDeletesBothPodsAndTheSecretsAndKeepsTheAnchor() {
        String runId = "TEST-run-cancelled";
        units.seedUnit(runId);

        units.runtime().cancel(handle(runId));

        assertNull(client.pods().inNamespace(NAMESPACE).withName(UnitNames.proxyPod(runId)).get());
        assertNull(client.pods().inNamespace(NAMESPACE).withName(UnitNames.unitPod(runId)).get());
        assertEquals(List.of(), units.secretsOf(runId), "a cancelled unit keeps no credential");
        ConfigMap anchor = units.anchorOf(runId);
        assertNotNull(anchor, "the anchor stays, so the unit is still discoverable");
        assertEquals(UnitTeardown.CANCELLED,
                anchor.getMetadata().getAnnotations().get(UnitTeardown.CANCELLED_ANNOTATION));
        assertEquals(List.of(handle(runId)), units.runtime().discoverUnits());
    }

    @Test
    void cancelTwiceDoesNothingTheSecondTime() {
        String runId = "TEST-run-cancelled-twice";
        units.seedUnit(runId);
        KubernetesRunRuntime runtime = units.runtime();
        runtime.cancel(handle(runId));
        String version = units.anchorOf(runId).getMetadata().getResourceVersion();
        int left = units.objectsOf(runId).size();

        assertDoesNotThrow(() -> runtime.cancel(handle(runId)));

        assertEquals(version, units.anchorOf(runId).getMetadata().getResourceVersion(), "the anchor was written again");
        assertEquals(left, units.objectsOf(runId).size());
    }

    @Test
    void anAnchorThatCannotBeReadStillLetsCancelDeleteEveryPodAndSecret() {
        // One failed read of the anchor must not leave a paid agent running, or a credential in its Secret. A 403, as
        // in CreateReadFailureTest: the client retries a 5xx with backoff.
        String runId = "TEST-run-cancel-unreadable";
        units.seedUnit(runId);
        server.expect().get().withPath("/api/v1/namespaces/" + NAMESPACE + "/configmaps/" + UnitNames.anchor(runId))
                .andReturn(403, "TEST forbidden").always();

        RuntimeCallFailedException failed = assertThrows(RuntimeCallFailedException.class,
                () -> units.runtime().cancel(handle(runId)));

        assertTrue(failed.getMessage().contains("the anchor " + UnitNames.anchor(runId) + ": the API server answered 403"),
                failed.getMessage());
        assertEquals(List.of(), units.podsOf(runId), "a pod was left running after a failed anchor read");
        assertEquals(List.of(), units.secretsOf(runId), "a Secret was left after a failed anchor read");
    }

    @Test
    void cancelBeforeTheUnitPodExistsStopsCreateFromMakingIt() {
        // A cancel marks the anchor before it stops anything. This is the moment between the two: the mark is set,
        // and create's proxy pod has started.
        String runId = "TEST-run-cancel-early";
        CompletableFuture<RunHandle> creating = units.createInBackground(runId);
        units.awaitPod(UnitNames.proxyPod(runId));
        units.markAnchorCancelled(runId);
        units.markProxiesStarted(runId);

        UnitNotStartedException stopped = assertInstanceOf(UnitNotStartedException.class, failureOf(creating));

        assertEquals(KubernetesRunRuntime.CANCELLED_BEFORE_START, stopped.detail());
        assertNull(client.pods().inNamespace(NAMESPACE).withName(UnitNames.proxyPod(runId)).get(),
                "the proxy pod, which holds the model credential, was left running");
    }

    @Test
    void aCancelWhileTheAgentStartsStopsTheUnit() {
        // The mark lands after create's first look and before the agent runs: create must look again, since the
        // cancel found no unit pod to stop when it ran.
        String runId = "TEST-run-cancel-late";
        CompletableFuture<RunHandle> creating = units.createInBackground(runId);
        units.markProxiesStarted(runId);
        units.awaitPod(UnitNames.unitPod(runId));
        units.markAnchorCancelled(runId);
        units.markAgentRunning(runId);

        UnitNotStartedException stopped = assertInstanceOf(UnitNotStartedException.class, failureOf(creating));

        assertEquals(KubernetesRunRuntime.CANCELLED_BEFORE_START, stopped.detail());
        assertEquals(List.of(), units.podsOf(runId), "a cancelled unit's pods were left running");
    }
}
