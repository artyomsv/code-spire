package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.LabelSelector;
import io.fabric8.kubernetes.api.model.LabelSelectorBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRule;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRuleBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPeer;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPeerBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPort;
import java.util.ArrayList;
import java.util.List;

/**
 * The NetworkPolicies of a verify attempt, one for each pod. The prepare pod clones from the forge, so it has a
 * publisher pod's way out. The checks pod runs code the agent wrote: it reaches the cluster's DNS and nothing else.
 * Neither takes anything in.
 */
final class VerifyPolicies {
    private static final List<NetworkPolicyPort> WEB_PORT =
            UnitPolicies.ports("TCP", List.of(RunUnitSpec.WEB_PROXY_PORT));

    private VerifyPolicies() {
    }

    static NetworkPolicy prepare(VerifyUnit unit) {
        return policy(unit, new Target(unit.preparePod(), VerifyNames.PREPARE_ROLE),
                UnitPolicies.towardsTheWeb(unit.config()));
    }

    /**
     * DNS stays open because the seal needs a control that answers: with none, a network that is down would read as a
     * network that is closed. It is a channel out of a pod that holds source and no credential.
     */
    static NetworkPolicy checks(VerifyUnit unit) {
        List<NetworkPolicyEgressRule> egress = new ArrayList<>(List.of(UnitPolicies.toDns(unit.config())));
        if (unit.spec().internet().throughAProxy() && unit.runId().isEmpty()) {
            // Beside DNS, the one port of this attempt's web proxy: what leaves from there is that pod's policy.
            egress.add(new NetworkPolicyEgressRuleBuilder().withTo(peer(unit, VerifyNames.WEB_ROLE))
                    .withPorts(WEB_PORT).build());
        }
        return policy(unit, new Target(unit.checksPod(), VerifyNames.CHECKS_ROLE), egress);
    }

    /**
     * The web proxy of an attempt whose checks may open hosts: it takes the checks pod of its own attempt on its one
     * port, and reaches what a unit's web proxy reaches ({@link UnitPolicies#openedWeb}).
     */
    static NetworkPolicy web(VerifyUnit unit) {
        return new NetworkPolicyBuilder()
                .withMetadata(unit.metadata(VerifyNames.policyOf(unit.webPod()), VerifyNames.WEB_ROLE))
                .withNewSpec()
                .withPodSelector(selector(unit, VerifyNames.WEB_ROLE))
                .withPolicyTypes("Ingress", "Egress")
                .addNewIngress().withFrom(new NetworkPolicyPeerBuilder().withPodSelector(new LabelSelectorBuilder()
                        .withMatchLabels(UnitNames.labels(unit.runId(), VerifyNames.CHECKS_ROLE)).build()).build())
                .withPorts(WEB_PORT).endIngress()
                .withEgress(UnitPolicies.openedWeb(unit.config(), unit.spec().internet().proxy()))
                .endSpec()
                .build();
    }

    /** Every selector names the attempt: another attempt's pod is no peer. */
    private static LabelSelector selector(VerifyUnit unit, String role) {
        return new LabelSelectorBuilder().withMatchLabels(VerifyNames.labels(unit, role)).build();
    }

    private static NetworkPolicyPeer peer(VerifyUnit unit, String role) {
        return new NetworkPolicyPeerBuilder().withPodSelector(selector(unit, role)).build();
    }

    /** The pod a policy is for: its name, which the policy's name follows, and its role label. */
    private record Target(String name, String role) {
    }

    private static NetworkPolicy policy(VerifyUnit unit, Target pod, List<NetworkPolicyEgressRule> egress) {
        return new NetworkPolicyBuilder()
                .withMetadata(unit.metadata(VerifyNames.policyOf(pod.name()), pod.role()))
                .withNewSpec()
                .withPodSelector(selector(unit, pod.role()))
                .withPolicyTypes("Ingress", "Egress")
                .withEgress(egress)
                .endSpec()
                .build();
    }
}
