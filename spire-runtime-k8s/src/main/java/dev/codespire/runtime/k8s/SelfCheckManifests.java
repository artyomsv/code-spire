package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.ContainerBuilder;
import io.fabric8.kubernetes.api.model.IntOrString;
import io.fabric8.kubernetes.api.model.LabelSelector;
import io.fabric8.kubernetes.api.model.LabelSelectorBuilder;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPeer;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPeerBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPort;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPortBuilder;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicySpec;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicySpecBuilder;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The cluster self-check's objects (M5-FR-38): an anchor ConfigMap, a listener, three probe pods and four policies.
 * Pure: nothing here calls the API server. Every object carries the check's id and is owned by its anchor, so a worker
 * killed mid-check leaves objects the next start can find by label and remove.
 *
 * <p>Every rule selects pods by label, never by {@code ipBlock}: some network plugins do not match a pod's address
 * with {@code ipBlock}, and the worker's canary is a pod.
 */
final class SelfCheckManifests {

    static final String ROLE = "selfcheck";
    static final String CHECK_LABEL = "dev.codespire/selfcheck";
    static final String PROBE_LABEL = "dev.codespire/probe";
    static final String LISTENER = "listener";
    static final String SEAL = PodSupport.SEAL;
    static final String LISTEN_COMMAND = "spire-listen";
    static final int LISTENER_PORT = 8080;

    private static final String NAMESPACE_NAME_LABEL = "kubernetes.io/metadata.name";
    private static final int LISTENER_STARTUP_PERIOD_SECONDS = 1;
    private static final int LISTENER_STARTUP_FAILURES = 60;
    private static final long DEADLINE_MARGIN_SECONDS = 60;

    /** A probe pod: its name, the seal key that means the cluster failed it, and that failure's reason. */
    enum Probe {
        PEER("peer", "open", ClusterNotFitException.EGRESS_NOT_ENFORCED),
        OPEN("open", "control", ClusterNotFitException.CANARY_UNREACHABLE),
        STRANGER("stranger", "open", ClusterNotFitException.INGRESS_NOT_ENFORCED);

        private final String probeName;
        private final String failingKey;
        private final String reason;

        Probe(String probeName, String failingKey, String reason) {
            this.probeName = probeName;
            this.failingKey = failingKey;
            this.reason = reason;
        }

        String probeName() {
            return probeName;
        }

        String reason() {
            return reason;
        }

        /** Whether the seal's line names the failure this probe exists to find. */
        boolean isFailedBy(String sealLine) {
            return sealLine.contains("\"" + failingKey + "\":");
        }
    }

    /** One check: its id, the arm's config and the anchor that owns its objects. */
    record Scope(String id, KubernetesRuntimeConfig config, OwnerReference anchor) {
    }

    private SelfCheckManifests() {
    }

    static String anchorName(String id) {
        return "selfcheck-" + id;
    }

    static String podName(String id, String probe) {
        return anchorName(id) + "-" + probe;
    }

    static Map<String, String> labels(String id) {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put(UnitNames.ROLE_LABEL, ROLE);
        labels.put(CHECK_LABEL, id);
        return Map.copyOf(labels);
    }

    private static Map<String, String> probeLabels(String id, String probe) {
        Map<String, String> labels = new LinkedHashMap<>(labels(id));
        labels.put(PROBE_LABEL, probe);
        return Map.copyOf(labels);
    }

    static ConfigMap anchor(String id, String namespace) {
        return new ConfigMapBuilder()
                .withNewMetadata().withName(anchorName(id)).withNamespace(namespace).withLabels(labels(id))
                .endMetadata()
                .build();
    }

    /**
     * {@code listener}: ingress from the peer only. {@code peer} and {@code stranger}: egress to the listener.
     * {@code open}: the open and stranger probes may reach the worker's pods on the canary port.
     */
    static List<NetworkPolicy> policies(Scope scope, ClusterSelfCheck.Worker worker) {
        String id = scope.id();
        NetworkPolicyPort listenerPort = tcp(LISTENER_PORT);
        NetworkPolicy listener = policy(scope, LISTENER, new NetworkPolicySpecBuilder()
                .withPodSelector(selectProbes(id, List.of(LISTENER)))
                .addNewIngress().withFrom(podPeer(id, Probe.PEER.probeName())).withPorts(listenerPort).endIngress()
                .withPolicyTypes("Ingress").build());
        NetworkPolicy peer = towardsListener(scope, Probe.PEER);
        NetworkPolicy stranger = towardsListener(scope, Probe.STRANGER);
        NetworkPolicyPeer workerPods = new NetworkPolicyPeerBuilder()
                .withNamespaceSelector(new LabelSelectorBuilder()
                        .withMatchLabels(Map.of(NAMESPACE_NAME_LABEL, worker.namespace())).build())
                .withPodSelector(new LabelSelectorBuilder().withMatchLabels(worker.podLabels()).build())
                .build();
        NetworkPolicy open = policy(scope, Probe.OPEN.probeName(), new NetworkPolicySpecBuilder()
                .withPodSelector(selectProbes(id, List.of(Probe.OPEN.probeName(), Probe.STRANGER.probeName())))
                .addNewEgress().withTo(workerPods).withPorts(tcp(worker.canaryPort())).endEgress()
                .withPolicyTypes("Egress").build());
        return List.of(listener, peer, open, stranger);
    }

    private static NetworkPolicy towardsListener(Scope scope, Probe probe) {
        return policy(scope, probe.probeName(), new NetworkPolicySpecBuilder()
                .withPodSelector(selectProbes(scope.id(), List.of(probe.probeName())))
                .addNewEgress().withTo(podPeer(scope.id(), LISTENER)).withPorts(tcp(LISTENER_PORT)).endEgress()
                .withPolicyTypes("Egress").build());
    }

    private static NetworkPolicy policy(Scope scope, String name, NetworkPolicySpec spec) {
        return new NetworkPolicyBuilder()
                .withMetadata(metadata(scope, podName(scope.id(), name), labels(scope.id())))
                .withSpec(spec)
                .build();
    }

    /** The check's pods whose probe label is one of {@code names}. */
    private static LabelSelector selectProbes(String id, List<String> names) {
        return new LabelSelectorBuilder().withMatchLabels(Map.of(CHECK_LABEL, id))
                .addNewMatchExpression().withKey(PROBE_LABEL).withOperator("In").withValues(names)
                .endMatchExpression().build();
    }

    private static NetworkPolicyPeer podPeer(String id, String probe) {
        return new NetworkPolicyPeerBuilder()
                .withPodSelector(new LabelSelectorBuilder().withMatchLabels(probeLabels(id, probe)).build()).build();
    }

    private static NetworkPolicyPort tcp(int port) {
        return new NetworkPolicyPortBuilder().withProtocol("TCP").withPort(new IntOrString(port)).build();
    }

    /** {@code spire-listen}, with a startup probe: the stranger's canary must listen before the stranger starts. */
    static Pod listener(Scope scope) {
        ContainerBuilder listen = PodSupport.armOwned(LISTENER, new PodSupport.ArmCommand(
                scope.config().publisherImage(), LISTEN_COMMAND, List.of("--port", String.valueOf(LISTENER_PORT))),
                ContainerResources.seal());
        PodSupport.listening(listen, LISTENER_PORT)
                .withStartupProbe(PodSupport.tcpStartup(LISTENER_PORT, LISTENER_STARTUP_PERIOD_SECONDS,
                        LISTENER_STARTUP_FAILURES));
        return pod(scope, LISTENER, listen.build());
    }

    /** The three probes in the order they are judged: peer, open, stranger. */
    static List<Pod> probes(Scope scope, ClusterSelfCheck.Worker worker, String listenerIp) {
        String listener = listenerIp + ":" + LISTENER_PORT;
        return List.of(
                seal(scope, Probe.PEER, new SealTargets(worker.canary(), listener)),
                seal(scope, Probe.OPEN, new SealTargets(scope.config().apiCanary(), worker.canary())),
                seal(scope, Probe.STRANGER, new SealTargets(listener, worker.canary())));
    }

    private record SealTargets(String canary, String control) {
    }

    /** The probes' seals name exactly their table's targets: the node canary is a unit's concern, not the check's. */
    private static Pod seal(Scope scope, Probe probe, SealTargets targets) {
        KubernetesRuntimeConfig config = scope.config().withNodeCanary(KubernetesRuntimeConfig.NodeCanary.NONE);
        return pod(scope, probe.probeName(),
                PodSupport.seal(List.of(targets.canary()), targets.control(), config));
    }

    /**
     * Every probe pod prefers a node that is not the control plane, as units do, so the check measures the network
     * plugin's agent on the nodes where units run rather than on the control-plane node.
     */
    private static Pod pod(Scope scope, String probe, Container container) {
        KubernetesRuntimeConfig config = scope.config();
        long deadline = config.unitStartTimeout().plus(config.sealDeadline()).toSeconds() + DEADLINE_MARGIN_SECONDS;
        return new PodBuilder()
                .withMetadata(metadata(scope, podName(scope.id(), probe), probeLabels(scope.id(), probe)))
                .withNewSpec()
                .withRestartPolicy("Never")
                .withAutomountServiceAccountToken(false)
                .withEnableServiceLinks(false)
                .withSecurityContext(PodSupport.podSecurity())
                .withActiveDeadlineSeconds(deadline)
                .withNewAffinity().withNodeAffinity(NodePlacement.awayFromControlPlane()).endAffinity()
                .withContainers(container)
                .endSpec()
                .build();
    }

    private static ObjectMeta metadata(Scope scope, String name, Map<String, String> labels) {
        return new ObjectMetaBuilder()
                .withName(name)
                .withNamespace(scope.config().namespace())
                .withLabels(labels)
                .withOwnerReferences(scope.anchor())
                .build();
    }
}
