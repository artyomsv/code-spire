package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.EnvVar;
import io.fabric8.kubernetes.api.model.EnvVarBuilder;
import io.fabric8.kubernetes.api.model.NodeAffinity;
import io.fabric8.kubernetes.api.model.NodeAffinityBuilder;
import java.util.List;

/**
 * Where a unit's pods stand towards their node (M5-FR-46). Each pod's seal probes its own node's kubelet, a target
 * that always listens; and both pods prefer a node that is not the control plane.
 */
final class NodePlacement {

    static final String NODE_IP_VARIABLE = "SPIRE_NODE_IP";
    static final int KUBELET_PORT = 10250;
    static final String CONTROL_PLANE_LABEL = "node-role.kubernetes.io/control-plane";
    static final String HOST_IP_FIELD = "status.hostIP";
    static final String DOES_NOT_EXIST = "DoesNotExist";
    static final int PREFERENCE_WEIGHT = 100;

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
                .withNewRequiredDuringSchedulingIgnoredDuringExecution()
                .addNewNodeSelectorTerm()
                .addNewMatchExpression().withKey("test-absent-label").withOperator(DOES_NOT_EXIST).endMatchExpression()
                .endNodeSelectorTerm()
                .endRequiredDuringSchedulingIgnoredDuringExecution()
                .build();
    }
}
