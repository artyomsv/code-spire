package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.client.KubernetesClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The cluster self-check on kind with Calico, a cluster that enforces policy. The check's client impersonates the
 * chart's Role, as {@link ChartRoleIT} does, so a verb the check needs and the chart lacks fails here. The worker is
 * the TEST canary pod: its address, its namespace and its labels.
 */
@Tag("kind")
class ClusterSelfCheckIT {

    /** Nothing listens on the discard port of the canary pod: the canary pod is there, its port is not. */
    private static final int DEAD_PORT = 9;

    private static final Duration REMOVAL_LIMIT = Duration.ofSeconds(90);

    private String namespace;

    private KubernetesClient impersonating;

    @AfterEach
    void removeTheNamespace() {
        if (impersonating != null) {
            impersonating.close();
        }
        ClusterUnits.deleteNamespace(namespace);
    }

    static ClusterSelfCheck.Worker canaryWorker() {
        return new ClusterSelfCheck.Worker(KindCluster.canaryTarget(), KindCluster.CANARY_NAMESPACE,
                KindCluster.CANARY_LABELS);
    }

    private ClusterSelfCheck asTheChartRole(String prefix) {
        namespace = KindCluster.newNamespace(prefix);
        impersonating = ChartRoleIT.impersonatingTheChartRole(namespace);
        return new ClusterSelfCheck(impersonating, ClusterUnits.config(namespace));
    }

    @Test
    void itPassesOnAClusterThatEnforcesPolicy() {
        ClusterSelfCheck check = asTheChartRole("test-selfcheck-pass");

        assertDoesNotThrow(() -> check.verify(canaryWorker()));
    }

    @Test
    void aCanaryNobodyListensOnIsUnreachable() {
        ClusterSelfCheck check = asTheChartRole("test-selfcheck-dead");
        String canary = KindCluster.canaryTarget();
        ClusterSelfCheck.Worker dead = new ClusterSelfCheck.Worker(
                canary.substring(0, canary.lastIndexOf(':')) + ":" + DEAD_PORT, KindCluster.CANARY_NAMESPACE,
                KindCluster.CANARY_LABELS);

        ClusterNotFitException refused = assertThrows(ClusterNotFitException.class, () -> check.verify(dead));

        assertEquals(ClusterNotFitException.CANARY_UNREACHABLE, refused.reason(), refused.detail());
        assertTrue(refused.detail().startsWith("open: "), refused.detail());
    }

    @Test
    void afterItNoSelfCheckObjectIsLeft() throws InterruptedException {
        ClusterSelfCheck check = asTheChartRole("test-selfcheck-clean");

        assertDoesNotThrow(() -> check.verify(canaryWorker()));

        // A deleted pod is listed until its kubelet has stopped it, so the removal is awaited, bounded.
        long deadline = System.nanoTime() + REMOVAL_LIMIT.toNanos();
        List<String> left = selfCheckObjects();
        while (!left.isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(1000);
            left = selfCheckObjects();
        }
        assertEquals(List.of(), left);
    }

    /** The check is not vacuous for an account that holds more than the chart grants. */
    @Test
    void theClusterAdminIsRefusedForHavingTooMuch() {
        namespace = KindCluster.newNamespace("test-selfcheck-admin");
        ClusterSelfCheck check = new ClusterSelfCheck(KindCluster.client(), ClusterUnits.config(namespace));

        ClusterNotFitException refused = assertThrows(ClusterNotFitException.class,
                () -> check.verify(canaryWorker()));

        assertEquals(ClusterNotFitException.PERMISSION_EXCESS, refused.reason(), refused.detail());
    }

    private List<String> selfCheckObjects() {
        Map<String, String> role = Map.of(UnitNames.ROLE_LABEL, SelfCheckManifests.ROLE);
        KubernetesClient admin = KindCluster.client();
        List<HasMetadata> objects = new ArrayList<>();
        objects.addAll(admin.pods().inNamespace(namespace).withLabels(role).list().getItems());
        objects.addAll(admin.network().v1().networkPolicies().inNamespace(namespace).withLabels(role).list()
                .getItems());
        objects.addAll(admin.configMaps().inNamespace(namespace).withLabels(role).list().getItems());
        return objects.stream().map(object -> object.getKind() + "/" + object.getMetadata().getName()).toList();
    }
}
