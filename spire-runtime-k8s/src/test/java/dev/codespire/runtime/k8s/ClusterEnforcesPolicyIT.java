package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.IntOrString;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyBuilder;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * Proves the cluster under test enforces network policy, so no later "this pod cannot reach X" result
 * is vacuous. A cluster whose CNI ignores policy would let every denied pod through and every such test
 * would pass for the wrong reason.
 */
@Tag("kind")
class ClusterEnforcesPolicyIT {

    @Test
    void aDeniedPodCannotReachTheCanaryAndAnAllowedPodCan() {
        String canary = KindCluster.canaryTarget();
        String namespace = KindCluster.newNamespace("test-policy");

        int denied = KindCluster.runToCompletion(namespace,
                new KindCluster.ProbePod("test-denied", "test-denied", KindCluster.tryDropOrReach(canary)),
                Duration.ofSeconds(60));
        assertEquals(KindCluster.EXIT_DROPPED, denied, "a pod under default-deny must time out against a canary "
                + "already proven to listen; 0 means it connected (no enforcement), "
                + KindCluster.EXIT_REFUSED + " means the connection was refused, not dropped");

        NetworkPolicy allowCanary = new NetworkPolicyBuilder()
                .withNewMetadata().withName("allow-canary").withNamespace(namespace).endMetadata()
                .withNewSpec()
                .withNewPodSelector().addToMatchLabels("app", "test-allowed").endPodSelector()
                .withPolicyTypes("Egress")
                .addNewEgress()
                // By labels, as the arm's own policies name a pod: some plugins (Cilium) never match a pod by ipBlock.
                .addNewTo()
                .withNewNamespaceSelector()
                .addToMatchLabels("kubernetes.io/metadata.name", KindCluster.CANARY_NAMESPACE).endNamespaceSelector()
                .withNewPodSelector().withMatchLabels(KindCluster.CANARY_LABELS).endPodSelector()
                .endTo()
                .addNewPort().withProtocol("TCP").withPort(new IntOrString(KindCluster.CANARY_PORT)).endPort()
                .endEgress()
                .endSpec()
                .build();
        KindCluster.client().network().v1().networkPolicies().inNamespace(namespace).resource(allowCanary).create();

        int allowed = KindCluster.runToCompletion(namespace,
                new KindCluster.ProbePod("test-allowed", "test-allowed", KindCluster.tryUntilConnected(canary)),
                Duration.ofSeconds(90));
        assertEquals(0, allowed, "a pod with an egress allowance could not reach the canary");
    }
}
