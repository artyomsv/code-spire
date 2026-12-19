package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The self-check's storage step on the mock API server (CRUD mode). That server has no admission step, so a claim made
 * with no class keeps none: it is the cluster with no default class. A class the server wrote is judged on the claim.
 */
@EnableKubernetesMockClient(crud = true)
class SelfCheckStorageTest {
    private static final String NAMESPACE = MockUnits.NAMESPACE;
    private static final String ID = "0000cccc";

    KubernetesMockServer server;
    KubernetesClient client;

    private SelfCheckStorage storage(String storageClass) {
        PublishSettings settings = new PublishSettings("2Gi", storageClass, Duration.ofSeconds(600));
        return new SelfCheckStorage(client, MockUnits.shortConfig().withPublish(settings));
    }

    private List<PersistentVolumeClaim> claims() {
        return client.persistentVolumeClaims().inNamespace(NAMESPACE).list().getItems();
    }

    @Test
    void aClusterThatGivesAClaimNoClassIsRefusedAndTheClaimIsRemoved() {
        ClusterNotFitException refused = assertThrows(ClusterNotFitException.class, () -> storage("").verify(ID));

        assertEquals(ClusterNotFitException.NO_STORAGE_CLASS, refused.reason());
        assertTrue(refused.detail().contains("SPIRE_RUN_K8S_DISK_STORAGE_CLASS"), refused.detail());
        assertEquals(List.of(), claims(), "the probe claim is removed whatever the answer was");
    }

    @Test
    void aNamedClassIsNotProbed() {
        assertDoesNotThrow(() -> storage("TEST-class").verify(ID));

        assertEquals(List.of(), claims(), "no claim is made when the deployment names its class");
    }

    /** A full quota of parked builds refuses the claim; the worker must still start, to publish them. */
    @Test
    void aClaimTheServerRefusesDecidesNothing() {
        server.expect().post().withPath("/api/v1/namespaces/" + NAMESPACE + "/persistentvolumeclaims")
                .andReturn(403, new StatusBuilder().withCode(403).withReason("Forbidden").build()).always();

        assertDoesNotThrow(() -> storage("").verify(ID));
    }

    @Test
    void theClassTheServerWroteIsAccepted() {
        PersistentVolumeClaim given = storage("").probe(ID);
        given.getSpec().setStorageClassName("TEST-default");

        assertDoesNotThrow(() -> SelfCheckStorage.judge(given));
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
