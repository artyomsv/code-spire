package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.LabelSelectorBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRule;
import java.util.List;

/**
 * The NetworkPolicies of a verify attempt, one for each pod. The prepare pod clones from the forge, so it has a
 * publisher pod's way out. The checks pod runs code the agent wrote: it reaches the cluster's DNS and nothing else.
 * Neither takes anything in.
 */
final class VerifyPolicies {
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
        return policy(unit, new Target(unit.checksPod(), VerifyNames.CHECKS_ROLE),
                List.of(UnitPolicies.toDns(unit.config())));
    }

    /** The pod a policy is for: its name, which the policy's name follows, and its role label. */
    private record Target(String name, String role) {
    }

    private static NetworkPolicy policy(VerifyUnit unit, Target pod, List<NetworkPolicyEgressRule> egress) {
        return new NetworkPolicyBuilder()
                .withMetadata(unit.metadata(VerifyNames.policyOf(pod.name()), pod.role()))
                .withNewSpec()
                .withPodSelector(new LabelSelectorBuilder()
                        .withMatchLabels(VerifyNames.labels(unit, pod.role())).build())
                .withPolicyTypes("Ingress", "Egress")
                .withEgress(egress)
                .endSpec()
                .build();
    }
}
