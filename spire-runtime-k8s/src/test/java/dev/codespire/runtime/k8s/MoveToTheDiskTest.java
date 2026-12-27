package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.MockUnits.handle;
import static dev.codespire.runtime.k8s.MovingUnit.NODE_A;
import static dev.codespire.runtime.k8s.MovingUnit.NODE_B;
import static dev.codespire.runtime.k8s.MovingUnit.avoided;
import static dev.codespire.runtime.k8s.MovingUnit.onlyNode;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import dev.codespire.runtime.RunHandle;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * The scheduler wrote the node of the unit's disk too late for the removal to see it, against the mock API server. The pair
 * is then on a node where its unit pod can never start.
 */
@EnableKubernetesMockClient(crud = true)
class MoveToTheDiskTest {

    private static final String RUN = "TEST-run-disk-elsewhere";
    private static final String IP_A = "198.51.100.1";
    private static final String IP_B = "198.51.100.2";
    private static final String IP_C = "198.51.100.3";

    KubernetesClient client;

    private MovingUnit unit;

    @BeforeEach
    void unit() {
        unit = new MovingUnit(client, TestUnits.pushing(RUN), 19);
    }

    /** The pair left node A and is on node B; its disk got node A after both looks at the claim. */
    private CompletableFuture<RunHandle> createWithItsDiskOnTheNodeItLeft() {
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeProxy(NODE_A, IP_A);
        unit.refuseUnitPod();
        assertEquals(List.of(NODE_A), avoided(unit.awaitNew(UnitNames.proxyPod(RUN))));
        unit.chooseTheNodeOfTheDisk(NODE_A);
        unit.placeProxy(NODE_B, IP_B);
        unit.refuseUnitPod();
        return creating;
    }

    @Test
    void aPairOnAnotherNodeThanItsDiskGoesToTheDisk() throws Exception {
        CompletableFuture<RunHandle> creating = createWithItsDiskOnTheNodeItLeft();

        Pod third = unit.placeProxy(NODE_A, IP_C);
        Pod unitPod = unit.awaitNew(UnitNames.unitPod(RUN));
        unit.runAgent(NODE_A);

        assertEquals(handle(RUN), creating.get(30, TimeUnit.SECONDS));
        assertEquals(NODE_A, onlyNode(third));
        assertEquals(IP_C, unitPod.getSpec().getHostAliases().getFirst().getIp());
    }

    /** No other node can take the unit, so it waits for room there and does not move in a circle. */
    @Test
    void aPairWhoseDiskIsOnAFullNodeWaitsThere() throws Exception {
        CompletableFuture<RunHandle> creating = createWithItsDiskOnTheNodeItLeft();
        unit.placeProxy(NODE_A, IP_C);
        unit.refuseUnitPod();

        MovingUnit.pause(5_000);

        assertNotNull(unit.proxyPod(), "the proxy pod was removed");
        assertEquals(NODE_A, unit.proxyPod().getSpec().getNodeName(), "the proxy pod was made again");
        assertNotNull(unit.unitPod(), "the unit pod was removed");
        assertFalse(unit.unitPod().getStatus().getConditions().isEmpty(), "the unit pod was made again");
        unit.runAgent(NODE_A);
        assertEquals(handle(RUN), creating.get(30, TimeUnit.SECONDS));
    }

    /** The search has ended, and still the pair cannot stay: its unit pod would wait to the end for nothing. */
    @Test
    void aPairThatWentBackToAWrongNodeGoesToTheDiskToo() throws Exception {
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeProxy(NODE_A, IP_A);
        unit.refuseUnitPod();
        unit.refuse(UnitNames.proxyPod(RUN), MovingUnit.FULL);
        assertEquals(List.of(), avoided(unit.awaitNew(UnitNames.proxyPod(RUN))));
        unit.chooseTheNodeOfTheDisk(NODE_A);
        unit.placeProxy(NODE_B, IP_B);
        unit.refuseUnitPod();

        Pod last = unit.placeProxy(NODE_A, IP_C);
        unit.awaitNew(UnitNames.unitPod(RUN));
        unit.runAgent(NODE_A);

        assertEquals(handle(RUN), creating.get(30, TimeUnit.SECONDS));
        assertEquals(NODE_A, onlyNode(last));
    }

    /** The proxy pod does not mount the disk, so the scheduler cannot know that this pod avoids the one right node. */
    @Test
    void aProxyPodThatNoOtherNodeTakesGoesToTheDisk() throws Exception {
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeProxy(NODE_A, IP_A);
        unit.refuseUnitPod();
        unit.awaitNew(UnitNames.proxyPod(RUN));
        unit.chooseTheNodeOfTheDisk(NODE_A);
        unit.refuse(UnitNames.proxyPod(RUN), MovingUnit.FULL);

        Pod next = unit.placeProxy(NODE_A, IP_B);
        unit.awaitNew(UnitNames.unitPod(RUN));
        unit.runAgent(NODE_A);

        assertEquals(handle(RUN), creating.get(30, TimeUnit.SECONDS));
        assertEquals(NODE_A, onlyNode(next));
    }

    /** It waits there while the claim names that node, and it is free as soon as the claim does not. */
    @Test
    void aProxyPodWhoseDiskLosesItsNodeGoesToAnyNode() throws Exception {
        CompletableFuture<RunHandle> creating = createWithItsDiskOnTheNodeItLeft();
        Pod bound = unit.refuse(UnitNames.proxyPod(RUN), MovingUnit.FULL);
        assertEquals(NODE_A, onlyNode(bound));
        MovingUnit.pause(4_500);
        assertEquals(bound.getMetadata().getUid(), unit.proxyPod().getMetadata().getUid(), "the proxy pod was made again");

        unit.takeBackTheNodeOfTheDisk();

        Pod free = unit.placeProxy(NODE_B, IP_C);
        unit.awaitNew(UnitNames.unitPod(RUN));
        unit.runAgent(NODE_B);
        assertEquals(handle(RUN), creating.get(30, TimeUnit.SECONDS));
        assertEquals(List.of(), avoided(free));
    }

    /** The proxy pod fits on the disk's node and the unit pod does not. Node B was never full, only the wrong one. */
    @Test
    void aUnitPodWhoseDiskLosesItsNodeLeavesThatNode() throws Exception {
        CompletableFuture<RunHandle> creating = createWithItsDiskOnTheNodeItLeft();
        unit.placeProxy(NODE_A, IP_C);
        unit.refuseUnitPod();

        unit.takeBackTheNodeOfTheDisk();

        Pod next = unit.placeProxy(NODE_B, IP_B);
        unit.awaitNew(UnitNames.unitPod(RUN));
        unit.runAgent(NODE_B);
        assertEquals(handle(RUN), creating.get(30, TimeUnit.SECONDS));
        assertEquals(List.of(NODE_A), avoided(next));
    }
}
