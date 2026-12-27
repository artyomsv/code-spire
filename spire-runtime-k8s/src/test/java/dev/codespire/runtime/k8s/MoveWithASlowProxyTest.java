package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static dev.codespire.runtime.k8s.MockUnits.handle;
import static dev.codespire.runtime.k8s.MovingUnit.NODE_A;
import static dev.codespire.runtime.k8s.MovingUnit.NODE_B;
import static dev.codespire.runtime.k8s.MovingUnit.avoided;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** What happens while the proxies of a unit take long to start, against the mock API server. */
@EnableKubernetesMockClient(crud = true)
class MoveWithASlowProxyTest {

    private static final String RUN = "TEST-run-slow-proxy";
    private static final String IP_A = "198.51.100.1";
    private static final String IP_B = "198.51.100.2";
    private static final String WEB_IP_B = "198.51.100.12";

    KubernetesClient client;

    KubernetesMockServer server;

    private static RunUnitSpec withWeb() {
        return TestUnits.pushing(RUN).withWeb(new EgressPolicy(EgressPolicy.Mode.REPORT, Set.of()));
    }

    private void startOnNodeB(MovingUnit unit) {
        unit.placeWeb(NODE_B, WEB_IP_B);
        unit.awaitNew(UnitNames.unitPod(RUN));
        unit.runAgent(NODE_B);
    }

    @Test
    void aWebPodWithoutRoomMovesTheUnitBeforeItsProxiesHaveStarted() throws Exception {
        MovingUnit unit = new MovingUnit(client, withWeb(), 9);
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeSlowProxy(NODE_A);
        unit.refuse(UnitNames.webPod(RUN), MovingUnit.FULL);

        Pod second = unit.placeProxy(NODE_B, IP_B);
        startOnNodeB(unit);

        assertEquals(handle(RUN), creating.get(30, TimeUnit.SECONDS));
        assertEquals(List.of(NODE_A), avoided(second));
    }

    /** No web pod can have a node before its proxy pod has one, so that time is not held against the node. */
    @Test
    void theTimeOfTheWebPodBeginsWhenTheProxyPodHasItsNode() throws Exception {
        MovingUnit unit = new MovingUnit(client, withWeb(), MovingUnit.config(50, 9));
        CompletableFuture<RunHandle> creating = unit.create();
        unit.refuse(UnitNames.webPod(RUN), MovingUnit.FULL);
        MovingUnit.pause(7_500);
        unit.placeProxy(NODE_A, IP_A);
        MovingUnit.pause(5_500);

        assertNotNull(unit.proxyPod(), "the proxy pod was removed too early");
        assertEquals(NODE_A, unit.proxyPod().getSpec().getNodeName(), "the unit moved too early");
        unit.placeProxy(NODE_B, IP_B);
        startOnNodeB(unit);
        assertEquals(handle(RUN), creating.get(30, TimeUnit.SECONDS));
    }

    /** The limit is 10 s here and the proxies start after 8 s: the move comes after about 11 s, not after 18 s. */
    @Test
    void theTimeOfARefusedWebPodGoesOnWhenTheProxiesHaveStarted() throws Exception {
        MovingUnit unit = new MovingUnit(client, withWeb(), MovingUnit.config(50, 9));
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeSlowProxy(NODE_A);
        unit.refuse(UnitNames.webPod(RUN), MovingUnit.FULL);
        long refused = System.nanoTime();
        MovingUnit.pause(8_000);
        unit.startSlowProxy(IP_A);

        unit.awaitNew(UnitNames.proxyPod(RUN));

        Duration took = Duration.ofNanos(System.nanoTime() - refused);
        assertTrue(took.compareTo(Duration.ofMillis(14_500)) < 0, "the time began again: " + took);
        unit.placeProxy(NODE_B, IP_B);
        startOnNodeB(unit);
        assertEquals(handle(RUN), creating.get(30, TimeUnit.SECONDS));
    }

    /**
     * The limit of an image is 10 s here. The web pod without room makes the unit move, and no other node takes it, so the
     * third proxy pod stands near second 6. The failure comes near second 10, and near second 16 if the time began again.
     */
    @Test
    void aMissingProxyImageFailsInItsTimeAlsoWhenTheWebPodHasNoRoom() {
        MovingUnit unit = new MovingUnit(client, withWeb(), 19);
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeProxyWithoutAnImage(NODE_A, IP_A);
        long missing = System.nanoTime();
        unit.refuse(UnitNames.webPod(RUN), MovingUnit.FULL);
        unit.refuse(UnitNames.proxyPod(RUN), MovingUnit.FULL);
        unit.placeProxyWithoutAnImage(NODE_A, IP_B);

        UnitNotStartedException failed =
                assertInstanceOf(UnitNotStartedException.class, MockUnits.failureOf(creating));

        Duration took = Duration.ofNanos(System.nanoTime() - missing);
        assertTrue(failed.imageProblem(), failed.detail());
        assertTrue(took.compareTo(Duration.ofSeconds(13)) < 0, "the time of the image began again: " + took);
    }

    /** One look every half second, at the two pods in turn: 10 in 5 s, and 20 without the second pause. */
    @Test
    void twoPodsAreNotReadMoreOftenThanOne() throws Exception {
        MovingUnit unit = new MovingUnit(client, withWeb(), 9);
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeSlowProxy(NODE_A);
        unit.awaitNew(UnitNames.webPod(RUN));

        int before = server.getRequestCount();
        MovingUnit.pause(5_000);
        int requests = server.getRequestCount() - before;

        assertTrue(requests <= 14, "the API server was asked " + requests + " times");
        unit.startSlowProxy(IP_B);
        startOnNodeB(unit);
        assertEquals(handle(RUN), creating.get(30, TimeUnit.SECONDS));
    }

    /** An API server that takes 5 s before the proxy pod is there. */
    private static final class SlowCreate extends DiskHandoff {

        private boolean isFirst = true;

        SlowCreate(KubernetesClient client, MovingUnit unit) {
            super(client, NAMESPACE, unit.config().publish());
        }

        @Override
        public Volume reader(String runId, String volumeName) {
            if (isFirst) {
                isFirst = false;
                MovingUnit.pause(5_000);
            }
            return super.reader(runId, volumeName);
        }
    }

    /** The proxies start 7.5 s after their pod was made: in time for its 10 s, and too late for the 5 s that were left. */
    @Test
    void theTimeOfTheFirstProxiesBeginsWhenTheirPodIsThere() throws Exception {
        MovingUnit unit = new MovingUnit(client, TestUnits.continued(RUN, "TEST-run-previous"), 9);
        CompletableFuture<RunHandle> starting = unit.startPods(new SlowCreate(client, unit));
        unit.awaitNew(UnitNames.proxyPod(RUN));
        MovingUnit.pause(7_500);

        unit.placeProxy(NODE_A, IP_A);
        unit.awaitNew(UnitNames.unitPod(RUN));
        unit.runAgent(NODE_A);

        assertEquals(handle(RUN), starting.get(30, TimeUnit.SECONDS));
    }
}
