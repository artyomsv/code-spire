package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static dev.codespire.runtime.k8s.MockUnits.failureOf;
import static dev.codespire.runtime.k8s.MockUnits.handle;
import static dev.codespire.runtime.k8s.MovingUnit.NODE_A;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.DeleteOptions;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.Status;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import io.fabric8.mockwebserver.http.RecordedRequest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A move that is cancelled, interrupted or refused half-way, against the mock API server: no pod may stay behind it. */
@EnableKubernetesMockClient(crud = true)
class MoveStoppedTest {

    private static final String RUN = "TEST-run-stopped-move";
    private static final String PODS = "/api/v1/namespaces/" + NAMESPACE + "/pods";
    private static final String ANCHOR = "/api/v1/namespaces/" + NAMESPACE + "/configmaps/" + UnitNames.anchor(RUN);
    private static final String IP = "198.51.100.1";

    KubernetesClient client;

    KubernetesMockServer server;

    private MockUnits units;
    private MovingUnit unit;

    @BeforeEach
    void units() {
        units = new MockUnits(client);
        unit = new MovingUnit(client, TestUnits.proxiedReview(RUN), 1);
    }

    /** A create whose unit pod exists and has no node yet; the move is about two seconds away. */
    private CompletableFuture<RunHandle> createOnAFullNode() {
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeProxy(NODE_A, IP);
        unit.refuseUnitPod();
        return creating;
    }

    private ConfigMap cancelledAnchor() {
        return new ConfigMapBuilder(units.anchorOf(RUN)).editMetadata()
                .addToAnnotations(UnitTeardown.CANCELLED_ANNOTATION, UnitTeardown.CANCELLED).endMetadata().build();
    }

    private static UnitNotStartedException notStarted(CompletableFuture<RunHandle> creating) {
        return assertInstanceOf(UnitNotStartedException.class, failureOf(creating));
    }

    private List<RecordedRequest> requests(String method, String path) throws InterruptedException {
        List<RecordedRequest> found = new ArrayList<>();
        int received = server.getRequestCount();
        for (int index = 0; index < received; index++) {
            RecordedRequest request = server.takeRequest(1, TimeUnit.SECONDS);
            if (method.equals(request.getMethod()) && request.getPath().replaceAll("\\?.*", "").equals(path)) {
                found.add(request);
            }
        }
        return found;
    }

    /** The cancel ran while the old pods were removed: it found none to stop, and it does not come again. */
    @Test
    void aCancelDuringTheRemovalMakesNoNewPod() throws Exception {
        CompletableFuture<RunHandle> creating = createOnAFullNode();
        ConfigMap marked = cancelledAnchor();
        server.expect().get().withPath(ANCHOR).andReturn(200, marked).always();

        assertEquals(UnitCreate.CANCELLED_BEFORE_START, notStarted(creating).detail());

        assertEquals(2, requests("POST", PODS).size(), "a pod was made after the cancel");
        assertEquals(List.of(), units.podsOf(RUN));
    }

    /** The mark came between the last look and the new proxy pod, which holds the model credential. */
    @Test
    void aCancelJustBeforeTheNewProxyPodRemovesItAgain() throws Exception {
        CompletableFuture<RunHandle> creating = createOnAFullNode();
        ConfigMap marked = cancelledAnchor();
        ConfigMap unmarked = units.anchorOf(RUN);
        server.expect().get().withPath(ANCHOR).andReturn(200, unmarked).once();
        server.expect().get().withPath(ANCHOR).andReturn(200, marked).always();

        assertEquals(UnitCreate.CANCELLED_BEFORE_START, notStarted(creating).detail());

        assertEquals(3, requests("POST", PODS).size());
        assertEquals(List.of(), units.podsOf(RUN));
    }

    @Test
    void aCancelWhileTheNewProxiesStartLeavesNoPodAndMakesNoUnitPod() throws Exception {
        CompletableFuture<RunHandle> creating = createOnAFullNode();
        unit.awaitNew(UnitNames.proxyPod(RUN));

        unit.runtime().cancel(handle(RUN));

        notStarted(creating);
        assertEquals(3, requests("POST", PODS).size(), "a unit pod was made after the cancel");
        assertEquals(List.of(), units.podsOf(RUN));
        assertEquals(List.of(), units.secretsOf(RUN));
    }

    /** The worker stops: the thread is interrupted, and the cleanup must work all the same. */
    @Test
    void aWorkerThatStopsDuringTheMoveLeavesNothing() throws Exception {
        AtomicReference<RuntimeException> failure = new AtomicReference<>();
        AtomicBoolean isInterrupted = new AtomicBoolean();
        KubernetesRunRuntime runtime = unit.runtime();
        Thread creating = new Thread(() -> {
            try {
                runtime.create(TestUnits.proxiedReview(RUN));
            } catch (RuntimeException failed) {
                failure.set(failed);
                isInterrupted.set(Thread.currentThread().isInterrupted());
            }
        });
        creating.start();
        unit.placeProxy(NODE_A, IP);
        unit.refuseUnitPod();
        unit.awaitNew(UnitNames.proxyPod(RUN));

        creating.interrupt();
        creating.join(TimeUnit.SECONDS.toMillis(30));

        assertInstanceOf(UnitNotStartedException.class, failure.get());
        assertTrue(isInterrupted.get(), "the worker must still see that it stops");
        assertEquals(List.of(), units.objectsOf(RUN));
    }

    /** The scheduler was faster than the removal: the agent may run already, so nothing of the unit is taken away. */
    @Test
    void aUnitPodThatGetsItsNodeAtTheLastMomentIsNotMoved() throws Exception {
        CompletableFuture<RunHandle> creating = unit.create();
        unit.placeProxy(NODE_A, IP);
        CountDownLatch asked = new CountDownLatch(1);
        Status changed = new StatusBuilder().withCode(409).withReason("Conflict").build();
        server.expect().delete().withPath(PODS + "/" + UnitNames.unitPod(RUN)).andReply(409, request -> {
            asked.countDown();
            return changed;
        }).always();
        unit.refuseUnitPod();
        Pod proxy = unit.proxyPod();
        assertTrue(asked.await(20, TimeUnit.SECONDS), "no move was tried");

        unit.runAgent(NODE_A);

        assertEquals(handle(RUN), creating.get(30, TimeUnit.SECONDS));
        assertEquals(proxy.getMetadata().getUid(), unit.proxyPod().getMetadata().getUid(), "the proxy pod was replaced");
        List<RecordedRequest> deletes = requests("DELETE", PODS + "/" + UnitNames.unitPod(RUN));
        assertFalse(deletes.isEmpty());
        for (RecordedRequest delete : deletes) {
            DeleteOptions options = client.getKubernetesSerialization().unmarshal(delete.getUtf8Body(), DeleteOptions.class);
            assertTrue(options.getPreconditions() != null && options.getPreconditions().getResourceVersion() != null,
                    "a delete by name alone takes a pod away that has a node by now");
        }
    }

    /** A new unit pod beside the old proxy pod would get an address that goes away. */
    @Test
    void anOldProxyPodThatDoesNotGoStopsTheMove() throws Exception {
        CompletableFuture<RunHandle> creating = createOnAFullNode();
        server.expect().delete().withPath(PODS + "/" + UnitNames.proxyPod(RUN))
                .andReturn(200, new StatusBuilder().withStatus("Success").build()).once();

        UnitNotStartedException failed = notStarted(creating);

        assertTrue(failed.detail().contains(UnitNames.proxyPod(RUN) + " could not be removed in time"), failed.detail());
        assertEquals(2, requests("POST", PODS).size(), "a second pair was made beside the old proxy pod");
        assertEquals(List.of(), units.objectsOf(RUN));
    }

    /** The answer to the first try was lost, and the client asked again: the pod is there, and it must not stay. */
    @Test
    void aNewProxyPodThatIsThereAlreadyFailsTheUnitAndLeavesNothing() {
        CompletableFuture<RunHandle> creating = createOnAFullNode();
        server.expect().post().withPath(PODS)
                .andReturn(409, new StatusBuilder().withCode(409).withReason("AlreadyExists").build()).once();

        UnitNotStartedException failed = notStarted(creating);

        assertTrue(failed.detail().contains("the API server answered 409"), failed.detail());
        assertEquals(List.of(), units.objectsOf(RUN));
    }
}
