package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.LabelSelector;
import io.fabric8.kubernetes.api.model.LabelSelectorRequirement;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.OwnerReferenceBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyEgressRule;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyIngressRule;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyPeer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SelfCheckManifestsTest {

    private static final String ID = "0badc0de";

    static final ClusterSelfCheck.Worker WORKER = new ClusterSelfCheck.Worker("192.0.2.30:39090", "test-worker-ns",
            Map.of("app.kubernetes.io/component", "test-run-worker"));

    private static final String LISTENER_IP = "198.51.100.40";

    private static final OwnerReference ANCHOR = new OwnerReferenceBuilder().withApiVersion("v1").withKind("ConfigMap")
            .withName(SelfCheckManifests.anchorName(ID)).withUid("TEST-uid").build();

    private static final SelfCheckManifests.Scope SCOPE = new SelfCheckManifests.Scope(ID, PodFixtures.CONFIG, ANCHOR);

    private static List<NetworkPolicy> policies() {
        return SelfCheckManifests.policies(SCOPE, WORKER);
    }

    private static List<Pod> pods() {
        List<Pod> pods = new ArrayList<>();
        pods.add(SelfCheckManifests.listener(SCOPE));
        pods.addAll(SelfCheckManifests.probes(SCOPE, WORKER, LISTENER_IP));
        return pods;
    }

    private static NetworkPolicy policy(String name) {
        return policies().stream()
                .filter(policy -> policy.getMetadata().getName().equals(SelfCheckManifests.podName(ID, name)))
                .findFirst().orElseThrow(() -> new AssertionError("no policy " + name));
    }

    private static Pod pod(String probe) {
        return pods().stream()
                .filter(pod -> pod.getMetadata().getName().equals(SelfCheckManifests.podName(ID, probe)))
                .findFirst().orElseThrow(() -> new AssertionError("no pod " + probe));
    }

    /** Whether a selector picks a pod with these labels (matchLabels and "In" expressions, the forms used here). */
    private static boolean selects(LabelSelector selector, Map<String, String> labels) {
        if (selector.getMatchLabels() != null) {
            for (Map.Entry<String, String> entry : selector.getMatchLabels().entrySet()) {
                if (!entry.getValue().equals(labels.get(entry.getKey()))) {
                    return false;
                }
            }
        }
        if (selector.getMatchExpressions() != null) {
            for (LabelSelectorRequirement expression : selector.getMatchExpressions()) {
                assertEquals("In", expression.getOperator());
                if (!expression.getValues().contains(labels.get(expression.getKey()))) {
                    return false;
                }
            }
        }
        return true;
    }

    private static Map<String, String> labelsOf(String probe) {
        return pod(probe).getMetadata().getLabels();
    }

    @Test
    void everyObjectCarriesTheCheckIdAndIsOwnedByItsAnchor() {
        List<HasMetadata> objects = new ArrayList<>(policies());
        objects.addAll(pods());
        assertEquals(4 + 4, objects.size());
        for (HasMetadata object : objects) {
            Map<String, String> labels = object.getMetadata().getLabels();
            assertEquals(SelfCheckManifests.ROLE, labels.get(UnitNames.ROLE_LABEL), object.getMetadata().getName());
            assertEquals(ID, labels.get(SelfCheckManifests.CHECK_LABEL), object.getMetadata().getName());
            assertEquals(List.of(ANCHOR), object.getMetadata().getOwnerReferences(), object.getMetadata().getName());
            assertEquals(PodFixtures.CONFIG.namespace(), object.getMetadata().getNamespace());
        }
        HasMetadata anchor = SelfCheckManifests.anchor(ID, PodFixtures.CONFIG.namespace());
        assertEquals(SelfCheckManifests.labels(ID), anchor.getMetadata().getLabels());
        assertTrue(anchor.getMetadata().getOwnerReferences() == null
                || anchor.getMetadata().getOwnerReferences().isEmpty(), "the anchor owns; it is not owned");
    }

    @Test
    void theListenerTakesIngressFromThePeerOnly() {
        NetworkPolicy listener = policy(SelfCheckManifests.LISTENER);
        assertTrue(selects(listener.getSpec().getPodSelector(), labelsOf(SelfCheckManifests.LISTENER)));
        assertEquals(List.of("Ingress"), listener.getSpec().getPolicyTypes());
        List<NetworkPolicyIngressRule> ingress = listener.getSpec().getIngress();
        assertEquals(1, ingress.size());
        assertEquals(1, ingress.getFirst().getFrom().size());
        NetworkPolicyPeer from = ingress.getFirst().getFrom().getFirst();
        assertTrue(selects(from.getPodSelector(), labelsOf("peer")));
        assertFalse(selects(from.getPodSelector(), labelsOf("open")));
        assertEquals(SelfCheckManifests.LISTENER_PORT, ingress.getFirst().getPorts().getFirst().getPort().getIntVal());
        for (NetworkPolicy other : policies()) {
            if (other != listener && !other.getMetadata().getName().equals(listener.getMetadata().getName())) {
                assertTrue(other.getSpec().getIngress() == null || other.getSpec().getIngress().isEmpty(),
                        other.getMetadata().getName() + " grants ingress");
            }
        }
    }

    @Test
    void theOpenPolicySelectsTheWorkerByNamespaceAndPodLabelsNeverByIpBlock() {
        NetworkPolicy open = policy("open");
        assertTrue(selects(open.getSpec().getPodSelector(), labelsOf("open")));
        assertTrue(selects(open.getSpec().getPodSelector(), labelsOf("stranger")));
        assertFalse(selects(open.getSpec().getPodSelector(), labelsOf("peer")));
        NetworkPolicyEgressRule egress = open.getSpec().getEgress().getFirst();
        NetworkPolicyPeer to = egress.getTo().getFirst();
        assertEquals(Map.of("kubernetes.io/metadata.name", WORKER.namespace()),
                to.getNamespaceSelector().getMatchLabels());
        assertEquals(WORKER.podLabels(), to.getPodSelector().getMatchLabels());
        assertEquals(39090, egress.getPorts().getFirst().getPort().getIntVal());
        for (NetworkPolicy policy : policies()) {
            List<NetworkPolicyPeer> peers = new ArrayList<>();
            policy.getSpec().getEgress().forEach(rule -> peers.addAll(rule.getTo()));
            policy.getSpec().getIngress().forEach(rule -> peers.addAll(rule.getFrom()));
            for (NetworkPolicyPeer peer : peers) {
                assertNull(peer.getIpBlock(), policy.getMetadata().getName() + " uses an ipBlock");
            }
        }
    }

    @Test
    void theStrangerMayLeaveTowardsTheListenerButIsNotInItsIngress() {
        NetworkPolicy stranger = policy("stranger");
        assertTrue(selects(stranger.getSpec().getPodSelector(), labelsOf("stranger")));
        NetworkPolicyPeer to = stranger.getSpec().getEgress().getFirst().getTo().getFirst();
        assertTrue(selects(to.getPodSelector(), labelsOf(SelfCheckManifests.LISTENER)));
        for (NetworkPolicyIngressRule rule : policy(SelfCheckManifests.LISTENER).getSpec().getIngress()) {
            for (NetworkPolicyPeer from : rule.getFrom()) {
                assertFalse(selects(from.getPodSelector(), labelsOf("stranger")),
                        "the stranger is in the listener's ingress, so ingress enforcement is not measured");
            }
        }
    }

    @Test
    void everyProbeIsRestrictedHoldsNoTokenAndHasRequestsAndLimits() {
        for (Pod pod : pods()) {
            String name = pod.getMetadata().getName();
            assertEquals(Boolean.FALSE, pod.getSpec().getAutomountServiceAccountToken(), name);
            assertEquals(Boolean.TRUE, pod.getSpec().getSecurityContext().getRunAsNonRoot(), name);
            assertEquals("Never", pod.getSpec().getRestartPolicy(), name);
            assertNotNull(pod.getSpec().getActiveDeadlineSeconds(), name);
            assertEquals(NodePlacement.awayFromControlPlane(), pod.getSpec().getAffinity().getNodeAffinity(), name);
            assertEquals(1, pod.getSpec().getContainers().size(), name);
            Container container = pod.getSpec().getContainers().getFirst();
            assertEquals(PodFixtures.CONFIG.publisherImage(), container.getImage(), name);
            assertEquals(Boolean.FALSE, container.getSecurityContext().getAllowPrivilegeEscalation(), name);
            assertEquals(List.of("ALL"), container.getSecurityContext().getCapabilities().getDrop(), name);
            assertTrue(container.getEnv() == null || container.getEnv().isEmpty(), name);
            assertEquals(2, container.getResources().getRequests().size(), name);
            assertEquals(2, container.getResources().getLimits().size(), name);
        }
        Container listener = pod(SelfCheckManifests.LISTENER).getSpec().getContainers().getFirst();
        assertEquals(List.of(SelfCheckManifests.LISTEN_COMMAND), listener.getCommand());
        assertEquals(List.of("--port", "8080"), listener.getArgs());
        assertNotNull(listener.getStartupProbe(), "the stranger must not start before the listener listens");
    }

    @Test
    void theThreeSealsHaveTheCanaryAndControlOfTheTable() {
        String listener = LISTENER_IP + ":8080";
        assertSeal("peer", WORKER.canary(), listener);
        assertSeal("open", PodFixtures.CONFIG.apiCanary(), WORKER.canary());
        assertSeal("stranger", listener, WORKER.canary());
    }

    private static void assertSeal(String probe, String canary, String control) {
        Container seal = pod(probe).getSpec().getContainers().getFirst();
        assertEquals(List.of(PodSupport.SEAL_COMMAND), seal.getCommand(), probe);
        List<String> arguments = seal.getArgs();
        assertEquals(List.of("--canary", canary, "--control", control), arguments.subList(0, 4), probe);
        assertEquals(1, arguments.stream().filter("--canary"::equals).count(), probe);
    }
}
