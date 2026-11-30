package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.client.KubernetesClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M5-AC-36: on a cluster whose CNI enforces no policy (flannel), the self-check refuses the cluster before any run.
 * The run namespace has its default-deny policy and the worker holds exactly the chart's Role, so only the probes can
 * find the fault: the peer reaches the worker's canary although its only allowed egress is the listener.
 */
@Tag("open-cluster")
class ClusterSelfCheckOpenIT {

    private String namespace;

    private KubernetesClient impersonating;

    @AfterEach
    void removeTheNamespace() {
        if (impersonating != null) {
            impersonating.close();
        }
        ClusterUnits.deleteNamespace(namespace);
    }

    @Test
    void aClusterThatEnforcesNothingIsRefusedForEgress() {
        namespace = KindCluster.newNamespace("test-selfcheck-open");
        impersonating = ChartRoleIT.impersonatingTheChartRole(namespace);
        ClusterSelfCheck check = new ClusterSelfCheck(impersonating, ClusterUnits.config(namespace));

        ClusterNotFitException refused = assertThrows(ClusterNotFitException.class,
                () -> check.verify(ClusterSelfCheckIT.canaryWorker()));

        assertEquals(ClusterNotFitException.EGRESS_NOT_ENFORCED, refused.reason(), refused.detail());
        assertTrue(refused.detail().startsWith("peer: "), refused.detail());
        assertTrue(refused.detail().contains(KindCluster.canaryTarget()), refused.detail());
    }
}
