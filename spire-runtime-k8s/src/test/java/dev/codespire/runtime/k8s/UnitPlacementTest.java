package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.Affinity;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodAffinityTerm;
import io.fabric8.kubernetes.api.model.PodAffinityTermBuilder;
import io.fabric8.kubernetes.api.model.PodAntiAffinity;
import io.fabric8.kubernetes.api.model.WeightedPodAffinityTerm;
import io.fabric8.kubernetes.api.model.WeightedPodAffinityTermBuilder;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.PodConditionBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static dev.codespire.runtime.k8s.MockUnits.failureOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A unit pod that cannot be placed on its proxy pod's node (the required pod affinity) stays Pending and
 * Unschedulable. The bounded start wait ends it as a unit that did not start, naming the scheduler's reason, against
 * the fabric8 mock API server ({@link MockUnits}). Both pods prefer a node that is not the control plane; for the unit
 * pod that preference sits beside the required term and never replaces it.
 */
@EnableKubernetesMockClient(crud = true)
class UnitPlacementTest {

    private static final String SCHEDULER_MESSAGE =
            "0/3 nodes are available: 1 Insufficient memory, 2 node(s) didn't match pod affinity rules.";

    KubernetesClient client;

    private MockUnits units;

    @BeforeEach
    void units() {
        units = new MockUnits(client);
    }

    private void markUnschedulable(String name) {
        units.awaitPod(name);
        client.pods().inNamespace(NAMESPACE).withName(name).editStatus(pod -> new PodBuilder(pod)
                .withNewStatus()
                .withPhase("Pending")
                .withConditions(new PodConditionBuilder().withType("PodScheduled").withStatus("False")
                        .withReason("Unschedulable").withMessage(SCHEDULER_MESSAGE).build())
                .endStatus()
                .build());
    }

    @Test
    void aUnitPodThatCannotJoinItsProxyPodsNodeFailsNamingTheSchedulersReason() {
        String runId = "TEST-run-unschedulable";
        CompletableFuture<RunHandle> creating = units.createInBackground(runId);
        units.markProxiesStarted(runId);
        markUnschedulable(UnitNames.unitPod(runId));

        UnitNotStartedException failed = assertInstanceOf(UnitNotStartedException.class, failureOf(creating));

        assertTrue(failed.detail().contains("not scheduled: Unschedulable " + SCHEDULER_MESSAGE), failed.detail());
        assertFalse(failed.imageProblem(), "a node with no room is the runtime's fault, not the image's");
        assertEquals(List.of(), units.podsOf(runId), "a pod of the failed create was left");
    }

    /** Plain HTTP to the model and fetch proxies stays on one node: U is required where its own P runs. */
    @Test
    void theUnitPodKeepsItsRequiredAffinityToItsProxyPodAndAddsThePreference() {
        Pod pod = PodFixtures.unitPod();
        PodAffinityTerm onProxyNode = new PodAffinityTermBuilder()
                .withNewLabelSelector()
                .withMatchLabels(Map.of(UnitNames.UNIT_LABEL, UnitNames.digest(PodFixtures.RUN),
                        UnitNames.ROLE_LABEL, "proxy"))
                .endLabelSelector()
                .withTopologyKey("kubernetes.io/hostname")
                .build();

        Affinity affinity = pod.getSpec().getAffinity();

        assertEquals(List.of(onProxyNode),
                affinity.getPodAffinity().getRequiredDuringSchedulingIgnoredDuringExecution());
        assertTrue(affinity.getPodAffinity().getPreferredDuringSchedulingIgnoredDuringExecution().isEmpty());
        assertNull(affinity.getPodAntiAffinity());
        assertEquals(NodePlacement.awayFromControlPlane(), affinity.getNodeAffinity());
        assertNull(pod.getSpec().getNodeName(), "a nodeName would skip the scheduler's resource check");
    }

    @Test
    void theProxyPodPrefersNodesThatAreNotControlPlane() {
        Pod pod = PodFixtures.proxyPod();

        Affinity affinity = pod.getSpec().getAffinity();

        assertEquals(NodePlacement.awayFromControlPlane(), affinity.getNodeAffinity());
        assertNull(affinity.getPodAffinity());
        assertNull(pod.getSpec().getNodeName());
    }

    /**
     * Units spread over the nodes: the proxy pod prefers a node with no proxy pod of ANY unit (the selector names the
     * role only, not this unit's digest), and the unit pod follows its proxy pod. Preferred, so a one-node cluster still
     * places every unit.
     */
    @Test
    void theProxyPodPrefersANodeWithNoOtherUnitsProxyPod() {
        Pod pod = PodFixtures.proxyPod();
        WeightedPodAffinityTerm apart = new WeightedPodAffinityTermBuilder()
                .withWeight(100)
                .withNewPodAffinityTerm()
                .withNewLabelSelector().withMatchLabels(Map.of(UnitNames.ROLE_LABEL, "proxy")).endLabelSelector()
                .withTopologyKey("kubernetes.io/hostname")
                .endPodAffinityTerm()
                .build();

        PodAntiAffinity antiAffinity = pod.getSpec().getAffinity().getPodAntiAffinity();

        assertEquals(List.of(apart), antiAffinity.getPreferredDuringSchedulingIgnoredDuringExecution());
        assertTrue(antiAffinity.getRequiredDuringSchedulingIgnoredDuringExecution().isEmpty(),
                "a required term would leave a unit unscheduled on a one-node cluster");
    }
}
