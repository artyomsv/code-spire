package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static dev.codespire.runtime.k8s.MovingUnit.NODE_A;
import static dev.codespire.runtime.k8s.MovingUnit.NODE_B;
import static dev.codespire.runtime.k8s.MovingUnit.avoided;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.net.HttpURLConnection;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** A move whose old proxy pod goes slowly, against the mock API server. */
@EnableKubernetesMockClient(crud = true)
class MoveWithASlowRemovalTest {

    private static final String RUN = "TEST-run-slow-removal";
    private static final String IP = "198.51.100.1";

    KubernetesClient client;

    KubernetesMockServer server;

    private void letTheProxyPodOutliveOneDelete() {
        server.expect().delete().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + UnitNames.proxyPod(RUN))
                .andReturn(HttpURLConnection.HTTP_OK, new StatusBuilder().withStatus("Success").build()).once();
    }

    private void awaitTheEndOfTheUnitPod() {
        client.pods().inNamespace(NAMESPACE).withName(UnitNames.unitPod(RUN))
                .waitUntilCondition(pod -> pod == null, 15, TimeUnit.SECONDS);
    }

    private void removeTheProxyPod() {
        client.pods().inNamespace(NAMESPACE).withName(UnitNames.proxyPod(RUN)).delete();
    }

    /**
     * The whole time is 22 s here, and to leave out a node takes 8 of them. The refusal counts near second 11, when that is
     * still enough. The old proxy pod is gone near second 17, when it is not.
     */
    @Test
    void aRemovalThatUsesUpTheTimeLeadsStraightToAnyNode() throws Exception {
        MovingUnit unit = new MovingUnit(client, TestUnits.proxiedReview(RUN), MovingUnit.config(20, 1));
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeProxy(NODE_A, IP);
        unit.awaitNew(UnitNames.unitPod(RUN));
        letTheProxyPodOutliveOneDelete();
        MovingUnit.pause(6_500);
        unit.refuseUnitPod();
        awaitTheEndOfTheUnitPod();
        assertNotNull(unit.proxyPod(), "the removal was not slow");
        MovingUnit.pause(6_000);

        removeTheProxyPod();

        assertEquals(List.of(), avoided(unit.awaitNew(UnitNames.proxyPod(RUN))));
        assertInstanceOf(UnitNotStartedException.class, MockUnits.failureOf(creating));
    }

    /** The claim named node B when the unit pod was deleted, and no node when the old proxy pod was gone. */
    @Test
    void aDiskThatLosesItsNodeDuringTheRemovalDoesNotBindTheNewPair() throws Exception {
        MovingUnit unit = new MovingUnit(client, TestUnits.pushing(RUN), 19);
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeProxy(NODE_A, IP);
        letTheProxyPodOutliveOneDelete();
        unit.awaitNew(UnitNames.unitPod(RUN));
        unit.chooseTheNodeOfTheDisk(NODE_B);
        unit.refuseUnitPod();
        awaitTheEndOfTheUnitPod();
        MovingUnit.pause(2_000);
        assertNotNull(unit.proxyPod(), "the removal was not slow");

        unit.takeBackTheNodeOfTheDisk();
        removeTheProxyPod();

        Pod next = unit.placeProxy(NODE_B, IP);
        unit.awaitNew(UnitNames.unitPod(RUN));
        unit.runAgent(NODE_B);
        assertEquals(MockUnits.handle(RUN), creating.get(30, TimeUnit.SECONDS));
        assertEquals(List.of(NODE_A), avoided(next));
    }
}
