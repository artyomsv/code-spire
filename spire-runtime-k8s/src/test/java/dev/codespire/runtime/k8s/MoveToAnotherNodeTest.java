package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static dev.codespire.runtime.k8s.MockUnits.handle;
import static dev.codespire.runtime.k8s.MovingUnit.NODE_A;
import static dev.codespire.runtime.k8s.MovingUnit.NODE_B;
import static dev.codespire.runtime.k8s.MovingUnit.avoided;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * A unit whose first node is full (artyomsv/code-spire#763), against the mock API server: {@link MovingUnit} is the
 * scheduler. How a move is stopped, and what may go wrong in it, is in {@link MoveStoppedTest}.
 */
@EnableKubernetesMockClient(crud = true)
class MoveToAnotherNodeTest {

    private static final String NODE_C = "test-node-c";
    private static final String IP_A = "198.51.100.1";
    private static final String IP_B = "198.51.100.2";
    private static final String IP_C = "198.51.100.3";
    private static final String IP_D = "198.51.100.4";
    private static final String WEB_IP_A = "198.51.100.11";
    private static final String WEB_IP_B = "198.51.100.12";
    private static final String NO_OTHER_NODE = "0/3 nodes are available: 1 node(s) didn't match Pod's node "
            + "affinity/selector, 2 node(s) had untolerated taint(s).";

    KubernetesClient client;

    private MovingUnit unitOf(RunUnitSpec spec) {
        return new MovingUnit(client, spec, 9);
    }

    @Test
    void aUnitWhoseNodeIsFullStartsOnAnotherNode() throws Exception {
        String runId = "TEST-run-moves";
        MovingUnit unit = unitOf(TestUnits.proxiedReview(runId));
        CompletableFuture<RunHandle> creating = unit.create();
        Pod firstProxy = unit.placeProxy(NODE_A, IP_A);
        Pod firstUnit = unit.refuseUnitPod();

        Pod secondProxy = unit.awaitNew(UnitNames.proxyPod(runId));
        assertEquals(List.of(handle(runId)), unit.runtime().discoverUnits(), "the watchdog lost the unit while it moved");
        unit.placeProxy(NODE_B, IP_B);
        Pod secondUnit = unit.awaitNew(UnitNames.unitPod(runId));
        unit.runAgent(NODE_B);

        assertEquals(handle(runId), creating.get(30, TimeUnit.SECONDS));
        assertEquals(List.of(), avoided(firstProxy));
        assertEquals(List.of(NODE_A), avoided(secondProxy));
        assertEquals(IP_B, secondUnit.getSpec().getHostAliases().getFirst().getIp(), "it calls the old proxy pod");
        assertEquals(firstUnit.getSpec().getAffinity(), secondUnit.getSpec().getAffinity(),
                "the unit pod must stay bound to its proxy pod's node");
    }

    /** The policies are not made again: they choose the pods by their labels, and each pod proves them with its seal. */
    @Test
    void thePairOnTheOtherNodeStandsUnderTheSamePoliciesAndSeals() throws Exception {
        String runId = "TEST-run-moves-sealed";
        MovingUnit unit = unitOf(TestUnits.proxiedReview(runId));
        CompletableFuture<RunHandle> creating = unit.create();
        Pod firstProxy = unit.placeProxy(NODE_A, IP_A);
        Pod firstUnit = unit.refuseUnitPod();
        Pod secondProxy = unit.placeProxy(NODE_B, IP_B);
        Pod secondUnit = unit.awaitNew(UnitNames.unitPod(runId));
        unit.runAgent(NODE_B);
        creating.get(30, TimeUnit.SECONDS);

        assertEquals(secondProxy.getMetadata().getLabels(), selectedBy(UnitNames.proxyPolicy(runId)));
        assertEquals(secondUnit.getMetadata().getLabels(), selectedBy(UnitNames.unitPolicy(runId)));
        assertEquals(firstProxy.getSpec().getInitContainers(), secondProxy.getSpec().getInitContainers());
        assertEquals(PodSupport.SEAL, secondProxy.getSpec().getInitContainers().getFirst().getName());
        assertEquals(firstUnit.getSpec().getInitContainers(), secondUnit.getSpec().getInitContainers());
        assertEquals(PodSupport.SEAL, secondUnit.getSpec().getInitContainers().getFirst().getName());
    }

    private Map<String, String> selectedBy(String policy) {
        NetworkPolicy found = client.network().v1().networkPolicies().inNamespace(NAMESPACE).withName(policy).get();
        return found.getSpec().getPodSelector().getMatchLabels();
    }

    /** One node, or storage that is tied to one: room on the first node can still come free. */
    @Test
    void withNoOtherNodeThePairGoesBackAndWaitsThere() throws Exception {
        String runId = "TEST-run-goes-back";
        MovingUnit unit = new MovingUnit(client, TestUnits.proxiedReview(runId), 19);
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeProxy(NODE_A, IP_A);
        unit.refuseUnitPod();
        Pod away = unit.refuse(UnitNames.proxyPod(runId), NO_OTHER_NODE);
        Pod back = unit.placeProxy(NODE_A, IP_B);
        unit.refuseUnitPod();
        Pod awayAgain = unit.refuse(UnitNames.proxyPod(runId), NO_OTHER_NODE);
        Pod last = unit.placeProxy(NODE_A, IP_C);
        Pod waiting = unit.refuseUnitPod();
        MovingUnit.pause(5_000);

        assertEquals(List.of(NODE_A), avoided(away));
        assertEquals(List.of(), avoided(back));
        assertEquals(List.of(NODE_A), avoided(awayAgain), "another node may have room by now");
        assertEquals(List.of(), avoided(last));
        assertEquals(waiting.getMetadata().getUid(), unit.unitPod().getMetadata().getUid(), "it moved again");
        unit.runAgent(NODE_A);
        assertEquals(handle(runId), creating.get(30, TimeUnit.SECONDS));
    }

    /** The first node was full only for a while, and the last node takes the proxy pod but never the unit pod. */
    @Test
    void afterTheLastMoveTheUnitCanStartOnTheFirstNode() throws Exception {
        String runId = "TEST-run-first-again";
        MovingUnit unit = unitOf(TestUnits.proxiedReview(runId));
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeProxy(NODE_A, IP_A);
        unit.refuseUnitPod();
        unit.placeProxy(NODE_B, IP_B);
        unit.refuseUnitPod();
        unit.placeProxy(NODE_C, IP_C);
        unit.refuseUnitPod();
        Pod back = unit.placeProxy(NODE_A, IP_D);
        Pod last = unit.awaitNew(UnitNames.unitPod(runId));
        unit.runAgent(NODE_A);

        assertEquals(handle(runId), creating.get(30, TimeUnit.SECONDS));
        assertEquals(List.of(), avoided(back));
        assertEquals(IP_D, last.getSpec().getHostAliases().getFirst().getIp());
    }

    /** The whole time is the one of a unit that never moved: a worker's ack budget counts it once. */
    @Test
    void aUnitThatFindsNoRoomAnywhereFailsInTheTimeOfOneStart() {
        String runId = "TEST-run-nowhere";
        MovingUnit unit = new MovingUnit(client, TestUnits.proxiedReview(runId), 4);
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeProxy(NODE_A, IP_A);
        long began = System.nanoTime();
        unit.refuseUnitPod();
        unit.placeProxy(NODE_B, IP_B);
        unit.refuseUnitPod();
        Pod third = unit.placeProxy(NODE_C, IP_C);
        unit.refuseUnitPod();
        Pod back = unit.placeProxy(NODE_A, IP_D);
        unit.refuseUnitPod();

        UnitNotStartedException failed = assertInstanceOf(UnitNotStartedException.class, MockUnits.failureOf(creating));

        Duration took = Duration.ofNanos(System.nanoTime() - began);
        assertEquals(List.of(NODE_A, NODE_B), avoided(third));
        assertEquals(List.of(), avoided(back));
        assertTrue(failed.detail().startsWith("no node with room was found for the pod " + UnitNames.unitPod(runId)),
                failed.detail());
        assertTrue(failed.detail().contains("not scheduled: Unschedulable " + MovingUnit.FULL), failed.detail());
        assertFalse(failed.imageProblem(), "a full node is the runtime's fault, not the image's");
        assertTrue(took.compareTo(Duration.ofSeconds(20)) < 0, "each move started the 15 s again: " + took);
        assertTrue(took.compareTo(Duration.ofSeconds(12)) > 0, "the last pair did not wait for room: " + took);
        assertEquals(List.of(), new MockUnits(client).objectsOf(runId));
    }

    /** The agent speaks plain HTTP to the web pod too, so it may not stay behind on the full node. */
    @Test
    void theWebPodMovesWithItsUnit() throws Exception {
        String runId = "TEST-run-web-moves";
        MovingUnit unit = unitOf(withWeb(runId));
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeProxy(NODE_A, IP_A);
        Pod firstWeb = unit.placeWeb(NODE_A, WEB_IP_A);
        unit.refuseUnitPod();
        unit.placeProxy(NODE_B, IP_B);
        Pod secondWeb = unit.placeWeb(NODE_B, WEB_IP_B);
        Pod secondUnit = unit.awaitNew(UnitNames.unitPod(runId));
        unit.runAgent(NODE_B);
        creating.get(30, TimeUnit.SECONDS);

        assertNotEquals(firstWeb.getMetadata().getUid(), secondWeb.getMetadata().getUid());
        assertEquals(WEB_IP_B, secondUnit.getSpec().getHostAliases().getLast().getIp());
    }

    @Test
    void aNodeWithNoRoomForTheWebPodIsLeftToo() throws Exception {
        String runId = "TEST-run-web-full";
        MovingUnit unit = unitOf(withWeb(runId));
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeProxy(NODE_A, IP_A);
        unit.refuse(UnitNames.webPod(runId), MovingUnit.FULL);
        Pod secondProxy = unit.placeProxy(NODE_B, IP_B);
        unit.placeWeb(NODE_B, WEB_IP_B);
        unit.awaitNew(UnitNames.unitPod(runId));
        unit.runAgent(NODE_B);

        assertEquals(handle(runId), creating.get(30, TimeUnit.SECONDS));
        assertEquals(List.of(NODE_A), avoided(secondProxy));
    }

    /** The proxy pod took most of the first wait. The new pair has the time of the agent, so a move is still of use. */
    @Test
    void aWebPodThatIsRefusedLateInTheFirstWaitStillMoves() throws Exception {
        String runId = "TEST-run-web-late";
        MovingUnit unit = new MovingUnit(client, withWeb(runId), MovingUnit.config(30, 9));
        CompletableFuture<RunHandle> creating = unit.create();
        unit.refuse(UnitNames.webPod(runId), MovingUnit.FULL);
        // The time of the web pod begins when the proxy pod has its node. Its 6 s then end near second 27: after
        // second 24, when 6 of the first 30 s are left, and before second 30. A slow machine has 2.5 s of room on both sides.
        MovingUnit.pause(20_500);
        unit.placeProxy(NODE_A, IP_A);

        Pod secondProxy = unit.placeProxy(NODE_B, IP_B);
        unit.placeWeb(NODE_B, WEB_IP_B);
        unit.awaitNew(UnitNames.unitPod(runId));
        unit.runAgent(NODE_B);

        assertEquals(handle(runId), creating.get(30, TimeUnit.SECONDS));
        assertEquals(List.of(NODE_A), avoided(secondProxy));
    }

    /** The first move begins the time of the agent, 10 + 1 + 4 s; the new proxies do not have the rest of the first 10 s. */
    @Test
    void theProxiesAfterAFirstWebMoveHaveTheTimeOfTheAgent() {
        String runId = "TEST-run-web-time";
        MovingUnit unit = new MovingUnit(client, withWeb(runId), 4);
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeProxy(NODE_A, IP_A);
        unit.refuse(UnitNames.webPod(runId), MovingUnit.FULL);
        unit.awaitNew(UnitNames.proxyPod(runId));

        String detail = assertInstanceOf(UnitNotStartedException.class, MockUnits.failureOf(creating)).detail();

        assertTrue(detail.contains("did not start within PT15S"), detail);
    }

    private static RunUnitSpec withWeb(String runId) {
        return TestUnits.pushing(runId).withWeb(new EgressPolicy(EgressPolicy.Mode.REPORT, Set.of()));
    }

    /** Without the claim in it, the scheduler could put the pair where the earlier build cannot be mounted. */
    @Test
    void aUnitThatStartsFromACheckpointKeepsItsClaimInTheNewProxyPod() throws Exception {
        String runId = "TEST-run-continued-moves";
        String previous = "TEST-run-previous";
        MovingUnit unit = unitOf(TestUnits.continued(runId, previous));
        CompletableFuture<RunHandle> starting = unit.startPods(new DiskHandoff(client, NAMESPACE, unit.config().publish()));
        unit.placeProxy(NODE_A, IP_A);
        unit.refuseUnitPod();

        Pod secondProxy = unit.placeProxy(NODE_B, IP_B);
        unit.awaitNew(UnitNames.unitPod(runId));
        unit.runAgent(NODE_B);
        starting.get(30, TimeUnit.SECONDS);

        assertEquals(List.of(NODE_A), avoided(secondProxy));
        assertTrue(secondProxy.getSpec().getVolumes().stream().anyMatch(volume -> volume.getPersistentVolumeClaim() != null
                && UnitNames.handoffClaim(previous).equals(volume.getPersistentVolumeClaim().getClaimName())));
    }
}
