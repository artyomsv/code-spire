package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import io.fabric8.mockwebserver.http.RecordedRequest;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The self-check's storage step on the mock API server (CRUD mode). That server has no admission step, so a claim made
 * with no class keeps none: it is the cluster with no default class. A class the server wrote is read from the claim.
 */
@EnableKubernetesMockClient(crud = true)
class SelfCheckStorageTest {
    private static final String NAMESPACE = MockUnits.NAMESPACE;
    private static final String ID = "0000cccc";
    private static final String CLAIMS = "/api/v1/namespaces/" + NAMESPACE + "/persistentvolumeclaims";

    KubernetesMockServer server;
    KubernetesClient client;

    private SelfCheckStorage storage(String storageClass) {
        PublishSettings settings = new PublishSettings("2Gi", storageClass, Duration.ofSeconds(600));
        return new SelfCheckStorage(client, MockUnits.shortConfig().withPublish(settings));
    }

    private List<PersistentVolumeClaim> claims() {
        return client.persistentVolumeClaims().inNamespace(NAMESPACE).list().getItems();
    }

    /** A worker that only reviews must start on a cluster with no storage: the step warns and refuses nothing. */
    @Test
    void aClusterThatGivesAClaimNoClassIsNotRefusedAndTheClaimIsRemoved() throws InterruptedException {
        assertDoesNotThrow(() -> storage("").report(ID));

        List<String> calls = claimCalls();
        assertEquals(2, calls.size(), calls.toString());
        assertTrue(calls.get(0).startsWith("POST " + CLAIMS), calls.toString());
        assertTrue(calls.get(1).startsWith("DELETE " + CLAIMS + "/" + SelfCheckStorage.claimName(ID)),
                "the claim is removed whatever the answer was: " + calls);
        assertEquals(List.of(), claims());
    }

    @Test
    void aNamedClassIsNotProbed() throws InterruptedException {
        assertDoesNotThrow(() -> storage("TEST-class").report(ID));

        assertEquals(List.of(), claimCalls(), "no claim is made when the deployment names its class");
    }

    /** The whole check asks for the class: without the call in ClusterSelfCheck no claim reaches the server. */
    @Test
    void theSelfCheckReportsTheStorageClassBeforeItsProbes() throws InterruptedException {
        ClusterSelfCheck check = new ClusterSelfCheck(client, MockUnits.shortConfig(), Clock.systemUTC());

        assertThrows(ClusterNotFitException.class, () -> check.afterAccess(SelfCheckManifestsTest.WORKER),
                "no kubelet runs here, so the probes end on their deadline");

        List<String> calls = claimCalls();
        assertEquals(1, calls.stream().filter(call -> call.startsWith("POST " + CLAIMS)).count(), calls.toString());
    }

    /** The calls that reached the server for claims, as "METHOD path", in order; a list call is not one of them. */
    private List<String> claimCalls() throws InterruptedException {
        List<String> calls = new ArrayList<>();
        int requests = server.getRequestCount();
        for (int index = 0; index < requests; index++) {
            // Already received, so none of these waits.
            RecordedRequest request = server.takeRequest(1, TimeUnit.SECONDS);
            boolean claim = request.getPath().startsWith(CLAIMS) && !"GET".equals(request.getMethod());
            if (claim) {
                calls.add(request.getMethod() + " " + request.getPath());
            }
        }
        return calls;
    }

    /** A full quota of parked builds refuses the claim; the worker must still start, to publish them. */
    @Test
    void aClaimTheServerRefusesDecidesNothing() {
        server.expect().post().withPath(CLAIMS)
                .andReturn(403, new StatusBuilder().withCode(403).withReason("Forbidden").build()).always();

        assertDoesNotThrow(() -> storage("").report(ID));
    }

    @Test
    void theClassIsTheOneTheServerWroteAndNoneIsEmpty() {
        PersistentVolumeClaim given = storage("").probe(ID);

        assertEquals("", SelfCheckStorage.givenClass(given));
        given.getSpec().setStorageClassName("TEST-default");
        assertEquals("TEST-default", SelfCheckStorage.givenClass(given));
    }

    /** No class in the probe (the server's default is what is asked), one node at a time, and the build's own size. */
    @Test
    void theProbeAsksForTheDefaultClassAtTheBuildsSize() {
        PersistentVolumeClaim probe = storage("").probe(ID);

        assertNull(probe.getSpec().getStorageClassName());
        assertEquals(List.of("ReadWriteOnce"), probe.getSpec().getAccessModes());
        assertEquals("2Gi", probe.getSpec().getResources().getRequests().get("storage").toString());
        assertEquals(SelfCheckManifests.labels(ID), probe.getMetadata().getLabels());
        assertEquals("selfcheck-" + ID + "-storage", probe.getMetadata().getName());
    }
}
