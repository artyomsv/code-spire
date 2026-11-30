package dev.codespire.runtime.k8s;

import dev.codespire.runtime.UnitNotStartedException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * M5-AC-2: on a cluster whose CNI enforces no network policy (flannel), a unit fails
 * {@code network_policy_not_enforced} and no agent ever runs. The seal is the only guard here: the policies exist
 * and do nothing. The unit uses real images throughout, so without the seal its agent would run.
 *
 * <p>Review focus 1 (M5-AC-30): a seal canary nothing listens on is refused or dropped, and either reads as blocked.
 * The worker's canary is such a target when the worker pod restarts or a unit carries an old pod IP. Each pod's seal
 * also probes its own node's kubelet, which always listens, so the proxy pod still fails its seal.
 */
@Tag("open-cluster")
class OpenClusterIT {

    /** TEST-NET-1 (RFC 5737): nothing listens there, so it reads as blocked even on a cluster that enforces nothing. */
    private static final String DEAD_CANARY = "192.0.2.1:9";

    private String namespace;

    /** The cluster's config whose only worker canary is {@link #DEAD_CANARY}. */
    private static KubernetesRuntimeConfig deadWorkerCanary(String namespace) {
        KubernetesRuntimeConfig base = ClusterUnits.config(namespace);
        return new KubernetesRuntimeConfig(base.namespace(), base.publisherImage(), base.egressImage(),
                List.of(DEAD_CANARY), base.apiCanary(), base.dnsAddress(), base.dnsNamespace(), base.dnsLabels(),
                base.extraAllowedCidrs(), base.extraDeniedCidrs(), base.sealRounds(), base.sealTimeout(),
                base.sealDeadline(), base.unitStartTimeout(), base.initTimeout(), base.agentRequestCpu(),
                base.agentRequestMemory(), base.nodeCanary());
    }

    @AfterEach
    void removeTheNamespace() {
        ClusterUnits.deleteNamespace(namespace);
    }

    @Test
    void aUnitOnAClusterThatEnforcesNoPolicyNeverRunsItsAgent() {
        namespace = KindCluster.newNamespace("test-open-unit");
        KubernetesRunRuntime runtime = ClusterUnits.runtime(ClusterUnits.config(namespace));
        String runId = ClusterUnits.runId();

        UnitNotStartedException failed = assertThrows(UnitNotStartedException.class,
                () -> runtime.create(ClusterUnits.unit(runId, "echo TEST-agent-line")));

        assertTrue(failed.detail().startsWith(UnitStart.POLICY_NOT_ENFORCED), failed.detail());
        assertTrue(ClusterUnits.agentNeverStarted(ClusterUnits.pod(namespace, UnitNames.unitPod(runId))),
                "the agent container started on a cluster that enforces no policy");
    }

    @Test
    void aDeadWorkerCanaryDoesNotSealTheProxyPod() {
        namespace = KindCluster.newNamespace("test-open-dead");
        KubernetesRunRuntime runtime = ClusterUnits.runtime(deadWorkerCanary(namespace));
        String runId = ClusterUnits.runId();

        UnitNotStartedException failed = assertThrows(UnitNotStartedException.class,
                () -> runtime.create(ClusterUnits.unit(runId, "echo TEST-agent-line")));

        // The proxy pod's seal fails first, naming its own node's kubelet as the target that answered.
        assertTrue(failed.detail().startsWith(UnitStart.POLICY_NOT_ENFORCED), failed.detail());
        assertTrue(failed.detail().contains(":" + NodePlacement.KUBELET_PORT + "\""), failed.detail());
        assertTrue(ClusterUnits.agentNeverStarted(ClusterUnits.pod(namespace, UnitNames.unitPod(runId))),
                "the agent container started on a cluster that enforces no policy");
    }

    /**
     * What {@code none} gives up: with the worker's canary dead, the proxy pod passes its seal. The unit pod is
     * created only after that, and its seal fails on the API canary instead.
     */
    @Test
    void withTheNodeCanaryOffTheSamePodSeals() {
        namespace = KindCluster.newNamespace("test-open-off");
        KubernetesRunRuntime runtime = ClusterUnits.runtime(
                deadWorkerCanary(namespace).withNodeCanary(KubernetesRuntimeConfig.NodeCanary.NONE));
        String runId = ClusterUnits.runId();

        UnitNotStartedException failed = assertThrows(UnitNotStartedException.class,
                () -> runtime.create(ClusterUnits.unit(runId, "echo TEST-agent-line")));

        assertTrue(failed.detail().startsWith(UnitStart.POLICY_NOT_ENFORCED), failed.detail());
        assertFalse(failed.detail().contains(":" + NodePlacement.KUBELET_PORT), failed.detail());
        assertTrue(failed.detail().contains(ClusterUnits.apiAddress()), failed.detail());
    }
}
