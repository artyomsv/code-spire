package dev.codespire.runtime.k8s;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The mirror of {@link NodeReachIT} for the cluster whose CNI enforces nothing: the same pod reaches
 * its own node's kubelet port.
 */
@Tag("open-cluster")
class NodeReachOpenIT {

    @Test
    void withNoPolicyAPodReachesItsOwnNodesKubelet() {
        String namespace = KindCluster.newNamespace("test-node-open");
        String target = "$" + KindCluster.NODE_IP_VARIABLE + ":" + KindCluster.KUBELET_PORT;

        int exit = KindCluster.runToCompletion(namespace,
                new KindCluster.ProbePod("test-node-open", "test-node-open",
                        KindCluster.tryDropOrReach(target)).withNodeIp(),
                Duration.ofSeconds(90));

        assertEquals(0, exit, "a pod with no policy could not reach its node's kubelet port");
    }
}
