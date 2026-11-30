package dev.codespire.runtime.k8s;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Measures the assumption behind the seal's node canary: under default-deny a pod cannot open TCP to
 * its own node's kubelet port. The pod learns its node's IP from {@code status.hostIP}, so the target
 * is the node the pod really runs on. {@link NodeReachOpenIT} is the mirror for a cluster with no policy.
 */
@Tag("kind")
class NodeReachIT {

    @Test
    void underDefaultDenyAPodCannotReachItsOwnNodesKubelet() {
        String namespace = KindCluster.newNamespace("test-node-deny");
        String target = "$" + KindCluster.NODE_IP_VARIABLE + ":" + KindCluster.KUBELET_PORT;

        int exit = KindCluster.runToCompletion(namespace,
                new KindCluster.ProbePod("test-node-denied", "test-node-denied",
                        KindCluster.tryDropOrReach(target)).withNodeIp(),
                Duration.ofSeconds(90));

        assertEquals(KindCluster.EXIT_DROPPED, exit, "a pod under default-deny must time out against its "
                + "node's kubelet port; 0 means it connected, " + KindCluster.EXIT_REFUSED
                + " means the connection was refused, not dropped");
    }
}
