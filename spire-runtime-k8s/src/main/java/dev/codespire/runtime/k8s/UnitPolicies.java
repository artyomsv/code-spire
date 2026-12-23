package dev.codespire.runtime.k8s;

import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.IntOrString;
import io.fabric8.kubernetes.api.model.LabelSelector;
import io.fabric8.kubernetes.api.model.LabelSelectorBuilder;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.networking.v1.IPBlockBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRule;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRuleBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPeer;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPeerBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPort;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPortBuilder;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The NetworkPolicies of a unit. The unit pod may open TCP only to its own proxy pod. The proxy pod takes
 * ingress only from its unit pod and reaches only the cluster's DNS and public addresses. The publisher pod of a unit
 * that pushes takes no ingress and has the proxy pod's way out. A unit whose agent may open the web has two more ({@link #web}).
 */
final class UnitPolicies {

    static final List<String> PRIVATE_RANGES = List.of("10.0.0.0/8", "172.16.0.0/12", "192.168.0.0/16",
            "169.254.0.0/16", "100.64.0.0/10", "127.0.0.0/8");

    static final String UNIT_ROLE = "unit";
    static final String PROXY_ROLE = "proxy";
    static final String PUBLISHER_ROLE = "publisher";
    static final String GATE_ROLE = "gate";
    static final String WEB_ROLE = "web";

    /** The model proxy, the fetch proxy and the fetch proxy's close port: all the unit may reach. */
    static final List<Integer> PROXY_PORTS =
            List.of(RunUnitSpec.MODEL_PROXY_PORT, RunUnitSpec.FETCH_PROXY_PORT, RunUnitSpec.FETCH_CLOSE_PORT);

    private static final String NAMESPACE_NAME_LABEL = "kubernetes.io/metadata.name";

    private static final int DNS_PORT = 53;

    private static final List<Integer> WEB_PORTS = List.of(443, 80);

    private static final String ANY_ADDRESS = "0.0.0.0/0";

    private UnitPolicies() {
    }

    static NetworkPolicy unit(String runId, KubernetesRuntimeConfig config, OwnerReference anchor) {
        NetworkPolicyEgressRule toProxy = new NetworkPolicyEgressRuleBuilder()
                .withTo(peer(runId, PROXY_ROLE))
                .withPorts(ports("TCP", PROXY_PORTS))
                .build();
        return new NetworkPolicyBuilder()
                .withNewMetadata()
                .withName(UnitNames.unitPolicy(runId))
                .withNamespace(config.namespace())
                .withLabels(UnitNames.labels(runId, UNIT_ROLE))
                .withOwnerReferences(anchor)
                .endMetadata()
                .withNewSpec()
                .withPodSelector(selector(runId, UNIT_ROLE))
                .withPolicyTypes("Ingress", "Egress")
                .withEgress(toProxy)
                .endSpec()
                .build();
    }

    /**
     * The cluster's DNS, public addresses, the private blocks the deployment allows (a self-hosted forge), and the build
     * store on its own port. Only for pods that run trusted code: an agent's web proxy has {@link #openedWeb}.
     */
    static List<NetworkPolicyEgressRule> towardsTheWeb(KubernetesRuntimeConfig config) {
        List<NetworkPolicyEgressRule> egress = new ArrayList<>();
        egress.add(toDns(config));
        egress.add(toPublicAddresses(config));
        egress.addAll(toBlocks(config.extraAllowedCidrs()));
        if (config.store() != null) {
            egress.add(toStore(config.store()));
        }
        return egress;
    }

    private static NetworkPolicyEgressRule toStore(StorePeer store) {
        NetworkPolicyPeerBuilder peer = new NetworkPolicyPeerBuilder();
        if (store.isBlock()) {
            peer.withIpBlock(new IPBlockBuilder().withCidr(store.cidr()).build());
        } else {
            peer.withNamespaceSelector(new LabelSelectorBuilder()
                            .withMatchLabels(Map.of(NAMESPACE_NAME_LABEL, store.namespace())).build())
                    .withPodSelector(new LabelSelectorBuilder().withMatchLabels(store.podLabels()).build());
        }
        return new NetworkPolicyEgressRuleBuilder().withTo(peer.build()).withPorts(ports("TCP", List.of(store.port()))).build();
    }

    /** The publisher pod reaches the forge itself and takes nothing in. It exists only once the unit pod has ended. */
    static NetworkPolicy publisher(String runId, KubernetesRuntimeConfig config, OwnerReference anchor) {
        return late(new UnitContext(null, config, anchor), runId, LatePublisher.PUSH);
    }

    /** The same policy for any publisher that runs after the agent, under its own name and for its own pod's label. */
    static NetworkPolicy late(UnitContext unit, String runId, LatePublisher kind) {
        return new NetworkPolicyBuilder()
                .withNewMetadata()
                .withName(kind.policyName(runId))
                .withNamespace(unit.config().namespace())
                .withLabels(UnitNames.labels(runId, kind.role()))
                .withOwnerReferences(unit.anchor())
                .endMetadata()
                .withNewSpec()
                .withPodSelector(selector(runId, kind.role()))
                .withPolicyTypes("Ingress", "Egress")
                .withEgress(towardsTheWeb(unit.config()))
                .endSpec()
                .build();
    }

    static NetworkPolicy proxy(String runId, KubernetesRuntimeConfig config, OwnerReference anchor) {
        return new NetworkPolicyBuilder()
                .withNewMetadata()
                .withName(UnitNames.proxyPolicy(runId))
                .withNamespace(config.namespace())
                .withLabels(UnitNames.labels(runId, PROXY_ROLE))
                .withOwnerReferences(anchor)
                .endMetadata()
                .withNewSpec()
                .withPodSelector(selector(runId, PROXY_ROLE))
                .withPolicyTypes("Ingress", "Egress")
                .addNewIngress()
                .withFrom(peer(runId, UNIT_ROLE))
                .withPorts(ports("TCP", PROXY_PORTS))
                .endIngress()
                .withEgress(towardsTheWeb(config))
                .endSpec()
                .build();
    }

    /**
     * A unit with a web proxy has these two beside its own: the unit pod may also open the proxy's port, and the web pod
     * takes ingress from its unit pod alone and reaches DNS and public addresses. The forge's private blocks are not
     * open to it. The agent's own blocks are, for a list of hosts only: an administrator named each of those.
     */
    static List<NetworkPolicy> web(UnitContext unit) {
        String runId = unit.runId();
        KubernetesRuntimeConfig config = unit.config();
        List<NetworkPolicyEgressRule> out = openedWeb(config, unit.spec().web());
        NetworkPolicyEgressRule toWebPod = new NetworkPolicyEgressRuleBuilder().withTo(peer(runId, WEB_ROLE))
                .withPorts(ports("TCP", List.of(RunUnitSpec.WEB_PROXY_PORT))).build();
        return List.of(
                new NetworkPolicyBuilder()
                        .withMetadata(PodSupport.metadata(UnitNames.toWebPolicy(runId), UNIT_ROLE, unit))
                        .withNewSpec().withPodSelector(selector(runId, UNIT_ROLE)).withPolicyTypes("Egress")
                        .withEgress(toWebPod).endSpec().build(),
                new NetworkPolicyBuilder()
                        .withMetadata(PodSupport.metadata(UnitNames.webPolicy(runId), WEB_ROLE, unit))
                        .withNewSpec().withPodSelector(selector(runId, WEB_ROLE)).withPolicyTypes("Ingress", "Egress")
                        .addNewIngress().withFrom(peer(runId, UNIT_ROLE))
                        .withPorts(ports("TCP", List.of(RunUnitSpec.WEB_PROXY_PORT))).endIngress()
                        .withEgress(out).endSpec().build());
    }

    /**
     * Where a web proxy may connect: DNS and public addresses, and for a list of hosts the private blocks the deployment
     * opened for agents. The forge's private blocks are never open to it.
     */
    static List<NetworkPolicyEgressRule> openedWeb(KubernetesRuntimeConfig config, EgressPolicy web) {
        boolean listed = web.mode() == EgressPolicy.Mode.ENFORCE;
        List<NetworkPolicyEgressRule> out = new ArrayList<>(List.of(toDns(config), toPublicAddresses(config)));
        out.addAll(toBlocks(listed ? config.agentAllowedCidrs() : List.of()));
        return out;
    }

    private static List<NetworkPolicyEgressRule> toBlocks(List<String> cidrs) {
        return cidrs.stream().map(cidr -> toWeb(new NetworkPolicyPeerBuilder()
                .withIpBlock(new IPBlockBuilder().withCidr(cidr).build()).build())).toList();
    }

    /** The cluster's DNS, over UDP and TCP, in its namespace and, when configured, its pods alone. */
    static NetworkPolicyEgressRule toDns(KubernetesRuntimeConfig config) {
        NetworkPolicyPeerBuilder dns = new NetworkPolicyPeerBuilder()
                .withNamespaceSelector(new LabelSelectorBuilder()
                        .withMatchLabels(Map.of(NAMESPACE_NAME_LABEL, config.dnsNamespace())).build());
        if (!config.dnsLabels().isEmpty()) {
            dns.withPodSelector(new LabelSelectorBuilder().withMatchLabels(config.dnsLabels()).build());
        }
        List<NetworkPolicyPort> dnsPorts = new ArrayList<>();
        dnsPorts.addAll(ports("UDP", List.of(DNS_PORT)));
        dnsPorts.addAll(ports("TCP", List.of(DNS_PORT)));
        return new NetworkPolicyEgressRuleBuilder().withTo(dns.build()).withPorts(dnsPorts).build();
    }

    private static NetworkPolicyEgressRule toPublicAddresses(KubernetesRuntimeConfig config) {
        return toWeb(publicAddresses(config));
    }

    /** Every address but the private ranges and the deployment's denied ones. */
    static NetworkPolicyPeer publicAddresses(KubernetesRuntimeConfig config) {
        List<String> except = new ArrayList<>(PRIVATE_RANGES);
        except.addAll(config.extraDeniedCidrs());
        return new NetworkPolicyPeerBuilder()
                .withIpBlock(new IPBlockBuilder().withCidr(ANY_ADDRESS).withExcept(except).build())
                .build();
    }

    private static NetworkPolicyEgressRule toWeb(NetworkPolicyPeer peer) {
        return new NetworkPolicyEgressRuleBuilder().withTo(peer).withPorts(ports("TCP", WEB_PORTS)).build();
    }

    private static LabelSelector selector(String runId, String role) {
        return new LabelSelectorBuilder().withMatchLabels(UnitNames.labels(runId, role)).build();
    }

    private static NetworkPolicyPeer peer(String runId, String role) {
        return new NetworkPolicyPeerBuilder().withPodSelector(selector(runId, role)).build();
    }

    static List<NetworkPolicyPort> ports(String protocol, List<Integer> numbers) {
        List<NetworkPolicyPort> ports = new ArrayList<>();
        for (int number : numbers) {
            ports.add(new NetworkPolicyPortBuilder().withProtocol(protocol).withPort(new IntOrString(number)).build());
        }
        return ports;
    }
}
