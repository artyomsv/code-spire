package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RunHandle;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A unit that pushes on a real cluster: what only a kubelet, a storage class and a network plugin can show. The agent's
 * work outlives its pod on the claim, the publisher's pod reads it as the same user, and the write credential comes into
 * the cluster after the agent has gone. Run with the chart's own Role, so a verb it lacks fails here.
 */
@Tag("kind")
class PushingUnitIT {

    private String namespace;

    private KubernetesClient worker;

    private KubernetesRunRuntime runtime;

    private final List<String> lines = new ArrayList<>();

    @BeforeEach
    void aWorkerWithTheChartsRole() {
        namespace = KindCluster.newNamespace("test-pushing");
        worker = ChartRoleIT.impersonatingTheChartRole(namespace);
        runtime = new KubernetesRunRuntime(worker, ClusterUnits.config(namespace),
                new RegistryImageReader(java.net.http.HttpClient.newHttpClient(), null));
    }

    @AfterEach
    void removeTheNamespace() {
        worker.close();
        ClusterUnits.deleteNamespace(namespace);
    }

    private Object publisherSecret(String runId) {
        return KindCluster.client().secrets().inNamespace(namespace)
                .withName(UnitNames.environmentSecret(runId, "publisher")).get();
    }

    private Object claim(String runId) {
        return KindCluster.client().persistentVolumeClaims().inNamespace(namespace)
                .withName(UnitNames.handoffClaim(runId)).get();
    }

    @Test
    void theWorkReachesAPublisherThatStartsAfterTheAgent() {
        String runId = ClusterUnits.runId();
        RunHandle handle = runtime.create(ClusterUnits.pushing(runId, "echo TEST-work > /handoff/work; sleep 3"));
        assertNull(publisherSecret(runId), "the write credential is in the cluster while the agent runs");
        assertNull(KindCluster.client().secrets().inNamespace(namespace)
                .withName(UnitNames.environmentSecret(runId, "fetch")).get(), "the clone's is the same token");
        assertNotNull(claim(runId));
        assertTrue(runtime.salvage(handle).salvaged());

        PublishEnd end = runtime.publish(handle, lines::add);

        assertEquals(PublishEnd.ended(), end, lines.toString());
        assertTrue(lines.contains("TEST-arguments --agent-ended"), lines.toString());
        assertTrue(lines.contains("TEST-handoff TEST-work"), lines.toString());
        assertTrue(lines.contains("TEST-credential present"), lines.toString());
        assertTrue(lines.contains("TEST-dns reached"), lines.toString());
        assertFalse(lines.contains("TEST-handoff-is-writable"), lines.toString());
        assertNull(publisherSecret(runId), "nothing needs the write credential any more");

        runtime.destroy(handle);

        assertNull(claim(runId), "the disk outlived its run");
        assertEquals(List.of(), runtime.discoverUnits());
    }

    @Test
    void aCancelledRunIsNeverPublished() {
        String runId = ClusterUnits.runId();
        RunHandle handle = runtime.create(ClusterUnits.pushing(runId, "sleep 600"));

        runtime.cancel(handle);

        assertEquals(PublishEnd.State.NOT_STARTED, runtime.publish(handle, lines::add).state());
        assertNull(publisherSecret(runId));
        runtime.destroy(handle);
        assertNull(claim(runId));
    }
}
