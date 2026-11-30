package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.NodeAffinity;
import io.fabric8.kubernetes.api.model.NodeSelectorRequirement;
import io.fabric8.kubernetes.api.model.PreferredSchedulingTerm;
import java.util.List;
import org.junit.jupiter.api.Test;

class NodePlacementTest {

    @Test
    void theNodeIpEntryHasAFieldRefAndNoValue() {
        EnvVar nodeIp = NodePlacement.nodeIp();

        assertEquals("SPIRE_NODE_IP", nodeIp.getName());
        assertNull(nodeIp.getValue());
        assertEquals("status.hostIP", nodeIp.getValueFrom().getFieldRef().getFieldPath());
        assertNull(nodeIp.getValueFrom().getSecretKeyRef());
        assertNull(nodeIp.getValueFrom().getConfigMapKeyRef());
    }

    @Test
    void theNodeCanaryIsTheKubeletOnTheExpandedNodeIp() {
        assertEquals("$(SPIRE_NODE_IP):10250", NodePlacement.nodeCanaryArgument());
        assertEquals(List.of("$(SPIRE_NODE_IP):10250"), NodePlacement.nodeCanaries(PodFixtures.CONFIG));
        assertEquals(List.of(), NodePlacement.nodeCanaries(
                PodFixtures.CONFIG.withNodeCanary(KubernetesRuntimeConfig.NodeCanary.NONE)));
    }

    /** A required term would leave a unit unschedulable on a cluster whose only node is the control plane. */
    @Test
    void thePreferenceIsPreferredNeverRequired() {
        NodeAffinity affinity = NodePlacement.awayFromControlPlane();

        assertNull(affinity.getRequiredDuringSchedulingIgnoredDuringExecution());
        assertEquals(1, affinity.getPreferredDuringSchedulingIgnoredDuringExecution().size());
        PreferredSchedulingTerm term = affinity.getPreferredDuringSchedulingIgnoredDuringExecution().get(0);
        assertEquals(100, term.getWeight());
        NodeSelectorRequirement notControlPlane = term.getPreference().getMatchExpressions().get(0);
        assertEquals("node-role.kubernetes.io/control-plane", notControlPlane.getKey());
        assertEquals("DoesNotExist", notControlPlane.getOperator());
        assertEquals(1, term.getPreference().getMatchExpressions().size());
    }
}
