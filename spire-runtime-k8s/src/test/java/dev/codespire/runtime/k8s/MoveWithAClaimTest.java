package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static dev.codespire.runtime.k8s.MockUnits.handle;
import static dev.codespire.runtime.k8s.MovingUnit.NODE_A;
import static dev.codespire.runtime.k8s.MovingUnit.NODE_B;
import static dev.codespire.runtime.k8s.MovingUnit.avoided;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import dev.codespire.runtime.RunHandle;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaimBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A unit with a disk of its own whose node is full, against the mock API server. The scheduler chooses the disk's node
 * before it writes the pod's, so for a while only the claim shows that the pod is about to start.
 */
@EnableKubernetesMockClient(crud = true)
class MoveWithAClaimTest {

    private static final String RUN = "TEST-run-claim-moves";
    private static final String IP_A = "198.51.100.1";
    private static final String IP_B = "198.51.100.2";

    KubernetesClient client;

    private MovingUnit unit;

    @BeforeEach
    void unit() {
        unit = new MovingUnit(client, TestUnits.pushing(RUN), 9);
    }

    private void chooseTheNodeOfTheClaim(String node) {
        client.persistentVolumeClaims().inNamespace(NAMESPACE).withName(UnitNames.handoffClaim(RUN))
                .edit(claim -> new PersistentVolumeClaimBuilder(claim).editMetadata()
                        .addToAnnotations("volume.kubernetes.io/selected-node", node).endMetadata().build());
    }

    @Test
    void aUnitWhoseDiskIsBeingMadeIsNotMoved() throws Exception {
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeProxy(NODE_A, IP_A);
        chooseTheNodeOfTheClaim(NODE_A);
        unit.refuseUnitPod();

        MovingUnit.pause(5_000);

        assertNotNull(unit.proxyPod(), "the proxy pod was removed");
        assertEquals(NODE_A, unit.proxyPod().getSpec().getNodeName(), "the proxy pod was made again");
        assertNotNull(unit.unitPod(), "the unit pod was removed");
        assertFalse(unit.unitPod().getStatus().getConditions().isEmpty(), "the unit pod was made again");
        unit.runAgent(NODE_A);
        assertEquals(handle(RUN), creating.get(30, TimeUnit.SECONDS));
    }

    /** A class that binds at once gives every claim its volume before a pod asks for it. */
    @Test
    void aUnitWhoseDiskWasBoundWithoutANodeMoves() throws Exception {
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeProxy(NODE_A, IP_A);
        client.persistentVolumeClaims().inNamespace(NAMESPACE).withName(UnitNames.handoffClaim(RUN))
                .edit(claim -> new PersistentVolumeClaimBuilder(claim).editSpec().withVolumeName("test-volume").endSpec()
                        .build());
        unit.refuseUnitPod();

        Pod secondProxy = unit.placeProxy(NODE_B, IP_B);
        unit.awaitNew(UnitNames.unitPod(RUN));
        unit.runAgent(NODE_B);

        assertEquals(handle(RUN), creating.get(30, TimeUnit.SECONDS));
        assertEquals(List.of(NODE_A), avoided(secondProxy));
    }

    /** The proxy pod does not mount the claim. Kept where it can go nowhere, it would use up the whole time. */
    @Test
    void aProxyPodThatNoOtherNodeTakesGoesBackWhateverTheClaimSays() throws Exception {
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeProxy(NODE_A, IP_A);
        unit.refuseUnitPod();
        unit.refuse(UnitNames.proxyPod(RUN), MovingUnit.FULL);
        chooseTheNodeOfTheClaim(NODE_A);

        Pod back = unit.placeProxy(NODE_A, IP_B);
        unit.awaitNew(UnitNames.unitPod(RUN));
        unit.runAgent(NODE_A);

        assertEquals(handle(RUN), creating.get(30, TimeUnit.SECONDS));
        assertEquals(List.of(), avoided(back));
    }
}
