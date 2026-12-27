package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.PublishEnd;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import io.fabric8.kubernetes.client.utils.Serialization;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A gate that was killed while it sent its build to a build store, and the second one that answers for it. */
@EnableKubernetesMockClient(crud = true)
class GateKilledTest {
    private static final String RUN = "TEST-run-gate-killed";
    private static final String NAMESPACE = HeldMocks.NAMESPACE;
    private static final String GATE = UnitNames.gatePod(RUN);
    private static final Map<String, String> STORE = Map.of("TEST_STORE", "TEST");
    private static final String KILLED = "Failed";

    KubernetesClient client;
    KubernetesMockServer server;

    private MockUnits units;
    private PublishStep step;
    private final List<String> first = new ArrayList<>();
    private final List<String> second = new ArrayList<>();
    private volatile String log = "TEST-first\n";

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
        server.expect().get().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + GATE
                + "/log?pretty=false&container=" + PublisherPod.PUBLISHER + "&limitBytes=" + FinishedLog.MAX_LATE_LOG_BYTES)
                .andReply(200, request -> log).always();
    }

    private void gateEnds(String phase, int exit) {
        units.setStatus(GATE, new MockUnits.Status(phase, null, List.of(MockUnits.ended(PodSupport.SEAL, 0)),
                List.of(MockUnits.ended(PublisherPod.PUBLISHER, exit))));
    }

    /** Its pod stays in the cluster, as one that was evicted does. */
    private void aGateThatWasKilled() throws Exception {
        CompletableFuture<PublishEnd> gating = CompletableFuture.supplyAsync(() -> step.publish(RUN, STORE, first::add));
        gateEnds(KILLED, 137);
        assertEquals(PublishEnd.State.UNREAD, gating.get(60, TimeUnit.SECONDS).state());
    }

    /** The new pod has the name of the old one, so it is told by its status, which no kubelet has written yet. */
    private void awaitTheSecondPod() throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        Pod pod = pod();
        while (pod == null || pod.getStatus() != null && KILLED.equals(pod.getStatus().getPhase())) {
            assertTrue(System.nanoTime() < deadline, "there is no second gate");
            Thread.sleep(100);
            pod = pod();
        }
    }

    private Pod pod() {
        return client.pods().inNamespace(NAMESPACE).withName(GATE).get();
    }

    private Object secret() {
        return client.secrets().inNamespace(NAMESPACE).withName(UnitNames.environmentSecret(RUN, "publisher")).get();
    }

    @Test
    void theSecondGateAnswersAndGetsNoWayToTheStore() throws Exception {
        aGateThatWasKilled();
        log = "TEST-second\n";
        CompletableFuture<PublishEnd> gating = CompletableFuture.supplyAsync(() -> step.gateAgain(RUN, second::add));
        awaitTheSecondPod();
        assertNotNull(secret(), "it clones with it");
        assertFalse(Serialization.asJson(secret()).contains("TEST_STORE"), "the link and the key were for the first gate");
        gateEnds("Succeeded", 0);

        assertEquals(PublishEnd.ended(), gating.get(60, TimeUnit.SECONDS));

        assertEquals(List.of("TEST-first"), first);
        assertEquals(List.of("TEST-second"), second);
        assertNull(secret(), "nothing needs it any more");
        assertEquals(PublishEnd.notStarted(PublishStep.NOT_HELD_HERE), step.gateAgain(RUN, second::add), "there is no third");
    }

    /** The node with the first one may be lost, and then the claim is still there too. */
    @Test
    void thereIsNoSecondGateWhileTheFirstOneCannotBeRemoved() throws Exception {
        aGateThatWasKilled();
        server.expect().delete().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + GATE)
                .andReturn(403, new StatusBuilder().withCode(403).withReason("Forbidden").build()).always();

        PublishEnd end = step.gateAgain(RUN, second::add);

        assertEquals(PublishEnd.State.NOT_STARTED, end.state(), end.reason());
        assertTrue(end.reason().contains("could not be removed"), end.reason());
        assertEquals(KILLED, pod().getStatus().getPhase(), "it is the first one");
        assertNull(secret());
    }

    @Test
    void aBuildThatWasCancelledMeanwhileGetsNoSecondGate() throws Exception {
        aGateThatWasKilled();
        units.markAnchorCancelled(RUN);

        assertEquals(PublishEnd.notStarted(PublishStep.CANCELLED), step.gateAgain(RUN, second::add));

        assertNull(pod());
        assertNull(secret());
    }

    /** A cancel and a park forget the unit, and with it the write credential that a second gate would get. */
    @Test
    void aUnitThatWasForgottenGetsNoSecondGate() throws Exception {
        aGateThatWasKilled();
        step.forget(RUN);

        assertEquals(PublishEnd.notStarted(PublishStep.NOT_HELD_HERE), step.gateAgain(RUN, second::add));

        assertEquals(KILLED, pod().getStatus().getPhase());
    }
}
