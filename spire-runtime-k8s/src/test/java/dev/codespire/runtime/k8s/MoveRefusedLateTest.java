package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static dev.codespire.runtime.k8s.MockUnits.failureOf;
import static dev.codespire.runtime.k8s.MockUnits.handle;
import static dev.codespire.runtime.k8s.MovingUnit.NODE_A;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** A move that the scheduler overtakes after it began, against the mock API server: the proxies stay where they are. */
@EnableKubernetesMockClient(crud = true)
class MoveRefusedLateTest {

    private static final String RUN = "TEST-run-overtaken";
    private static final String IP = "198.51.100.1";

    KubernetesClient client;

    KubernetesMockServer server;

    /** The scheduler chooses the disk's node between the two looks at the claim, and the pod's delete still succeeds. */
    private static final class DiskPlacedLate extends DiskHandoff {

        private final Runnable atTheSecondLook;
        private int looks;

        DiskPlacedLate(KubernetesClient client, MovingUnit unit, Runnable atTheSecondLook) {
            super(client, NAMESPACE, unit.config().publish());
            this.atTheSecondLook = atTheSecondLook;
        }

        @Override
        public Optional<String> nodeOf(String runId) {
            looks++;
            if (looks == 2) {
                atTheSecondLook.run();
            }
            return looks >= 2 ? Optional.of(NODE_A) : Optional.empty();
        }
    }

    private MovingUnit pushing() {
        return new MovingUnit(client, TestUnits.pushing(RUN), 9);
    }

    /** A start whose unit pod is removed, with the disk placed on the first node just before that. */
    private CompletableFuture<RunHandle> overtaken(MovingUnit unit, Runnable atTheSecondLook) {
        CompletableFuture<RunHandle> starting = unit.startPods(new DiskPlacedLate(client, unit, atTheSecondLook));
        unit.placeProxy(NODE_A, IP);
        unit.refuseUnitPod();
        return starting;
    }

    @Test
    void aDiskThatIsPlacedDuringTheRemovalKeepsTheProxies() throws Exception {
        MovingUnit unit = pushing();
        CompletableFuture<RunHandle> starting = overtaken(unit, () -> { });

        Pod second = unit.awaitNew(UnitNames.unitPod(RUN));
        unit.runAgent(NODE_A);

        assertEquals(handle(RUN), starting.get(30, TimeUnit.SECONDS));
        assertEquals(NODE_A, unit.proxyPod().getSpec().getNodeName(), "the proxy pod was made again");
        assertEquals(IP, second.getSpec().getHostAliases().getFirst().getIp());
    }

    @Test
    void aCancelDuringThatRemovalMakesNoNewUnitPod() {
        MovingUnit unit = pushing();
        CompletableFuture<RunHandle> starting = overtaken(unit, () -> new MockUnits(client).markAnchorCancelled(RUN));

        assertEquals(UnitCreate.CANCELLED_BEFORE_START, notStarted(starting).detail());

        assertNull(unit.unitPod(), "a unit pod was made after the cancel");
    }

    /** The cancel came between the look and the new unit pod, and found no pod to stop. */
    @Test
    void aCancelJustBeforeThatUnitPodEndsTheStartAtOnce() {
        MovingUnit unit = pushing();
        CompletableFuture<RunHandle> starting = overtaken(unit, () -> unit.cancelAfterOneLook(server));

        assertEquals(UnitCreate.CANCELLED_BEFORE_START, notStarted(starting).detail());
    }

    /** Nothing was removed, so the first proxies still have the time they began with. */
    @Test
    void aWebPodThatIsNotMovedKeepsItsOwnTime() throws Exception {
        MovingUnit unit = new MovingUnit(client,
                TestUnits.pushing(RUN).withWeb(new EgressPolicy(EgressPolicy.Mode.REPORT, Set.of())), 4);
        CountDownLatch asked = MovingUnit.refuseDeletes(server, UnitNames.webPod(RUN));
        CompletableFuture<RunHandle> starting =
                unit.startPods(new DiskHandoff(client, NAMESPACE, unit.config().publish()));
        unit.placeProxy(NODE_A, IP);
        unit.refuse(UnitNames.webPod(RUN), MovingUnit.FULL);
        assertTrue(asked.await(20, TimeUnit.SECONDS), "no move was tried");

        unit.bind(UnitNames.webPod(RUN), NODE_A);

        String detail = notStarted(starting).detail();
        assertTrue(detail.contains("did not start within " + unit.config().unitStartTimeout()), detail);
    }

    private static UnitNotStartedException notStarted(CompletableFuture<RunHandle> starting) {
        return assertInstanceOf(UnitNotStartedException.class, failureOf(starting));
    }
}
