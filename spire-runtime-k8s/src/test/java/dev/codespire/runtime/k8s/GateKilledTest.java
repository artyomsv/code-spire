package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.PublishEnd;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A gate that is killed or taken away while it sends its build to a build store. */
@EnableKubernetesMockClient(crud = true)
class GateKilledTest {
    private static final String RUN = "TEST-run-gate-killed";
    private static final String NAMESPACE = HeldMocks.NAMESPACE;
    private static final Map<String, String> STORE = Map.of("TEST_STORE", "TEST");
    private static final String CHECKPOINT = "{\"event\":\"checkpoint\",\"head\":\"TEST\"}";
    private static final String DONE = "{\"event\":\"gate_done\",\"head\":\"TEST\"}";

    KubernetesClient client;
    KubernetesMockServer server;

    private MockUnits units;
    private PublishStep step;
    private final List<String> lines = new ArrayList<>();
    private final CountDownLatch twoReads = new CountDownLatch(2);

    @BeforeEach
    void anEndedAgentOfAHeldBuild() {
        units = new MockUnits(client);
        HeldMocks held = new HeldMocks(client);
        UnitContext unit = held.unit(RUN);
        step = new PublishStep(client, MockUnits.shortConfig(), held.disk());
        held.seedAnchor(RUN, Map.of());
        client.pods().inNamespace(NAMESPACE).resource(UnitPod.of(unit, PodFixtures.PROXY_IP, held.disk())).create();
        units.setStatus(UnitNames.unitPod(RUN), new MockUnits.Status("Succeeded", null, List.of(), List.of()));
        step.hold(unit);
    }

    /** The answer to every read of the gate's log. */
    private void gatePrints(String log, CountDownLatch wasRead) {
        server.expect().get().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + UnitNames.gatePod(RUN)
                + "/log?pretty=false&container=" + PublisherPod.PUBLISHER + "&limitBytes=" + FinishedLog.MAX_LATE_LOG_BYTES)
                .andReply(200, request -> {
                    wasRead.countDown();
                    return log;
                }).always();
    }

    private CompletableFuture<PublishEnd> aGateAtWork(Map<String, String> store) {
        CompletableFuture<PublishEnd> gating = CompletableFuture.supplyAsync(() -> step.publish(RUN, store, lines::add));
        units.setStatus(UnitNames.gatePod(RUN), new MockUnits.Status("Running", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 0)), List.of(MockUnits.started(PublisherPod.PUBLISHER))));
        return gating;
    }

    private void takeThePodAway() {
        client.pods().inNamespace(NAMESPACE).withName(UnitNames.gatePod(RUN)).delete();
    }

    private Object secret() {
        return client.secrets().inNamespace(NAMESPACE).withName(UnitNames.environmentSecret(RUN, "publisher")).get();
    }

    /** A drained node takes the pod and its log. */
    @Test
    void whatTheGateSaidBeforeItsPodWasTakenAwayIsHandedOver() throws Exception {
        CountDownLatch wasRead = new CountDownLatch(1);
        gatePrints(CHECKPOINT + "\n" + DONE + "\n", wasRead);
        CompletableFuture<PublishEnd> gating = aGateAtWork(STORE);
        assertTrue(wasRead.await(30, TimeUnit.SECONDS), "nobody read the log of the gate at work");
        takeThePodAway();

        assertEquals(PublishEnd.unread(PublishStep.POD_GONE), gating.get(60, TimeUnit.SECONDS));

        assertEquals(List.of(CHECKPOINT, DONE), lines);
        assertNull(secret(), "the credential goes whatever was read");
    }

    /** It may not have reached the last bundle, so nobody gets its checkpoint. */
    @Test
    void aGateThatWasTakenAwayBeforeItWasDoneHandsNothingOver() throws Exception {
        gatePrints(CHECKPOINT + "\n", twoReads);
        CompletableFuture<PublishEnd> gating = aGateAtWork(STORE);
        assertTrue(twoReads.await(60, TimeUnit.SECONDS), "a gate that is not done is read again");
        takeThePodAway();

        assertEquals(PublishEnd.unread(PublishStep.POD_GONE), gating.get(60, TimeUnit.SECONDS));

        assertEquals(List.of(), lines);
    }

    /** Its pod stays and has its log. Each line comes once, although the log was read before too. */
    @Test
    void theLinesOfAKilledGateAreHandedOverOnce() throws Exception {
        CountDownLatch wasRead = new CountDownLatch(1);
        gatePrints(CHECKPOINT + "\n" + DONE + "\n", wasRead);
        CompletableFuture<PublishEnd> gating = aGateAtWork(STORE);
        assertTrue(wasRead.await(30, TimeUnit.SECONDS), "nobody read the log of the gate at work");
        units.setStatus(UnitNames.gatePod(RUN), new MockUnits.Status("Failed", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 0)),
                List.of(MockUnits.ended(PublisherPod.PUBLISHER, 137, "OOMKilled"))));

        PublishEnd end = gating.get(60, TimeUnit.SECONDS);

        assertEquals(PublishEnd.State.UNREAD, end.state());
        assertTrue(end.reason().contains("137"), end.reason());
        assertEquals(List.of(CHECKPOINT, DONE), lines);
    }
}
