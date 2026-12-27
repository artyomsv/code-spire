package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.EnvVarBuilder;
import io.fabric8.kubernetes.api.model.NodeAffinity;
import io.fabric8.kubernetes.api.model.NodeAffinityBuilder;
import io.fabric8.kubernetes.api.model.NodeSelector;
import io.fabric8.kubernetes.api.model.NodeSelectorBuilder;
import io.fabric8.kubernetes.api.model.NodeSelectorRequirement;
import io.fabric8.kubernetes.api.model.NodeSelectorRequirementBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodAntiAffinity;
import io.fabric8.kubernetes.api.model.PodAntiAffinityBuilder;
import io.fabric8.kubernetes.api.model.PodBuilder;
import java.util.List;
import java.util.Map;

/**
 * Where a unit's pods stand towards their node (M5-FR-46). Each pod's seal probes its own node's kubelet, a target
 * that always listens; both pods prefer a node that is not the control plane, and a unit prefers a node that runs no
 * other unit.
 */
final class NodePlacement {

    static final String NODE_IP_VARIABLE = "SPIRE_NODE_IP";
    static final int KUBELET_PORT = 10250;
    static final String CONTROL_PLANE_LABEL = "node-role.kubernetes.io/control-plane";
    static final String HOST_IP_FIELD = "status.hostIP";
    static final String DOES_NOT_EXIST = "DoesNotExist";
    static final int PREFERENCE_WEIGHT = 100;
    static final String NODE_NAME_FIELD = "metadata.name";
    static final String NOT_IN = "NotIn";
    static final String IN = "In";

    private NodePlacement() {
    }

    /**
     * The node's IP from the downward API. It carries no value: a downward-API volume cannot hold
     * {@code status.hostIP}, so this is the one environment entry a unit's pods have.
     */
    static EnvVar nodeIp() {
        return new EnvVarBuilder()
                .withName(NODE_IP_VARIABLE)
                .withNewValueFrom().withNewFieldRef().withFieldPath(HOST_IP_FIELD).endFieldRef().endValueFrom()
                .build();
    }

    /** The kubelet expands {@code $(VAR)} in a container's arguments from that container's environment. */
    static String nodeCanaryArgument() {
        return "$(" + NODE_IP_VARIABLE + "):" + KUBELET_PORT;
    }

    /** The node canary, when the config probes it; none otherwise. */
    static List<String> nodeCanaries(KubernetesRuntimeConfig config) {
        return config.nodeCanary() == KubernetesRuntimeConfig.NodeCanary.KUBELET
                ? List.of(nodeCanaryArgument())
                : List.of();
    }

    /**
     * The proxy pod prefers a node with no other unit's proxy pod, and its unit pod follows it there. Without it the
     * scheduler put every unit on one node: the node with the most free requests that also held the unit images (44 of
     * 44 units on one of five workers, homelab 2026-12-15), where eight clones at once slowed each other's start by
     * half. Preferred, never required: a one-node cluster, or a full one, still places every unit.
     */
    static PodAntiAffinity apartFromOtherUnits() {
        return new PodAntiAffinityBuilder()
                .addNewPreferredDuringSchedulingIgnoredDuringExecution()
                .withWeight(PREFERENCE_WEIGHT)
                .withNewPodAffinityTerm()
                .withNewLabelSelector().withMatchLabels(Map.of(UnitNames.ROLE_LABEL, UnitPolicies.PROXY_ROLE))
                .endLabelSelector()
                .withTopologyKey(UnitPod.HOSTNAME_TOPOLOGY)
                .endPodAffinityTerm()
                .endPreferredDuringSchedulingIgnoredDuringExecution()
                .build();
    }

    /**
     * Preferred, never required: a cluster whose only node is the control plane (kind, a single-node homelab) still
     * places the unit.
     */
    static NodeAffinity awayFromControlPlane() {
        return new NodeAffinityBuilder()
                .addNewPreferredDuringSchedulingIgnoredDuringExecution()
                .withWeight(PREFERENCE_WEIGHT)
                .withNewPreference()
                .addNewMatchExpression().withKey(CONTROL_PLANE_LABEL).withOperator(DOES_NOT_EXIST).endMatchExpression()
                .endPreference()
                .endPreferredDuringSchedulingIgnoredDuringExecution()
                .build();
    }

    /**
     * The proxy pod, kept off the nodes that had no room for its unit. By the node's own name, which is what
     * {@code spec.nodeName} holds: the hostname label may have another value, and the worker may not read nodes.
     */
    static Pod awayFrom(Pod proxy, List<String> fullNodes) {
        if (fullNodes.isEmpty()) {
            return proxy;
        }
        // One requirement for each node, all in one term: the API server takes one value in a field requirement.
        return requiring(proxy, fullNodes.stream().map(node -> nodeName(NOT_IN, node)).toList());
    }

    /** The proxy pod, on the node where the unit's disk is and nowhere else. */
    static Pod onlyOn(Pod proxy, String node) {
        return requiring(proxy, List.of(nodeName(IN, node)));
    }

    private static NodeSelectorRequirement nodeName(String operator, String node) {
        return new NodeSelectorRequirementBuilder()
                .withKey(NODE_NAME_FIELD).withOperator(operator).withValues(node).build();
    }

    private static Pod requiring(Pod proxy, List<NodeSelectorRequirement> fields) {
        NodeSelector required = new NodeSelectorBuilder()
                .addNewNodeSelectorTerm().withMatchFields(fields).endNodeSelectorTerm().build();
        return new PodBuilder(proxy).editSpec().editAffinity().editNodeAffinity()
                .withRequiredDuringSchedulingIgnoredDuringExecution(required)
                .endNodeAffinity().endAffinity().endSpec().build();
    }
}
