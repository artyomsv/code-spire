package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.PublishEnd.State;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import io.fabric8.kubernetes.client.utils.Serialization;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What follows a held build's agent: the gate's pod, never the pod that pushes. */
@EnableKubernetesMockClient(crud = true)
class GateStepTest {
    private static final String RUN = "TEST-run-gate";
    private static final String NAMESPACE = HeldMocks.NAMESPACE;

    KubernetesClient client;
    KubernetesMockServer server;

    private MockUnits units;
    private PublishStep step;
    private final List<String> lines = new ArrayList<>();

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

    private Object secret() {
        return client.secrets().inNamespace(NAMESPACE).withName(UnitNames.environmentSecret(RUN, "publisher")).get();
    }

    private Object pod(String name) {
        return client.pods().inNamespace(NAMESPACE).withName(name).get();
    }

    @Test
    void theGatesLinesAreHandedOverItsCredentialIsDroppedAndNoPublisherPodIsMade() throws Exception {
        server.expect().get().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + UnitNames.gatePod(RUN)
                + "/log?pretty=false&container=" + PublisherPod.PUBLISHER + "&limitBytes=" + FinishedLog.MAX_LATE_LOG_BYTES)
                .andReturn(200, "TEST-checkpoint\n").always();
        CompletableFuture<PublishEnd> gating = CompletableFuture.supplyAsync(() -> step.publish(RUN, Map.of(), lines::add));
        units.awaitPod(UnitNames.gatePod(RUN));
        assertNotNull(secret(), "the gate clones with it");
        units.setStatus(UnitNames.gatePod(RUN), new MockUnits.Status("Succeeded", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 0)), List.of(MockUnits.ended(PublisherPod.PUBLISHER, 0))));

        assertEquals(State.ENDED, gating.get(30, TimeUnit.SECONDS).state());

        assertEquals(List.of("TEST-checkpoint"), lines);
        assertNull(secret(), "nothing needs it any more");
        assertNull(pod(UnitNames.publisherPod(RUN)), "a gate never pushes, and is never taken for a publication");
        assertNull(client.network().v1().networkPolicies().inNamespace(NAMESPACE)
                .withName(UnitNames.publisherPolicy(RUN)).get(), "the watchdog reads that policy as a publication");
    }

    /** The link writes and the key opens the build, so they live as long as this one pod, and only its Secret has them. */
    @Test
    void onlyTheGatesSecretHoldsWhatItNeedsForTheStoreAndItGoesWithTheGate() throws Exception {
        server.expect().get().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + UnitNames.gatePod(RUN)
                + "/log?pretty=false&container=" + PublisherPod.PUBLISHER + "&limitBytes=" + FinishedLog.MAX_LATE_LOG_BYTES)
                .andReturn(200, "TEST-checkpoint\n").always();
        CompletableFuture<PublishEnd> gating = CompletableFuture.supplyAsync(
                () -> step.publish(RUN, Map.of("SPIRE_STORE_KEY", "TEST-data-key"), lines::add));
        units.awaitPod(UnitNames.gatePod(RUN));

        String everything = Serialization.asJson(secret());
        assertTrue(everything.contains(encoded("TEST-data-key")), "the gate has no key");
        assertTrue(everything.contains(PublishStep.STORE_BUDGET_SECONDS), "the gate does not know how long it may take");
        assertFalse(Serialization.asJson(client.pods().inNamespace(NAMESPACE).list()).contains("TEST-data-key"));
        assertFalse(Serialization.asJson(client.configMaps().inNamespace(NAMESPACE).list()).contains("TEST-data-key"));
        units.setStatus(UnitNames.gatePod(RUN), new MockUnits.Status("Succeeded", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 0)), List.of(MockUnits.ended(PublisherPod.PUBLISHER, 0))));

        gating.get(60, TimeUnit.SECONDS);

        assertNull(secret());
    }

    private static String encoded(String value) {
        return Base64.getEncoder().encodeToString(value.getBytes(StandardCharsets.UTF_8));
    }

    /** What is used before the pod exists counts too, and a gate with nothing left is told so instead of a negative. */
    @Test
    void theStoreGetsWhatTheGateDoesNotNeed() {
        Map<String, String> store = Map.of("TEST_STORE", "TEST");
        long timeout = MockUnits.shortConfig().publish().timeout().toSeconds();

        assertEquals(String.valueOf(timeout - 60 - 5),
                step.withBudget(store, Duration.ofSeconds(5)).get(PublishStep.STORE_BUDGET_SECONDS));
        assertEquals("0", step.withBudget(store, Duration.ofSeconds(timeout)).get(PublishStep.STORE_BUDGET_SECONDS));
        assertEquals("TEST", step.withBudget(store, Duration.ZERO).get("TEST_STORE"));
        assertEquals(Map.of(), step.withBudget(Map.of(), Duration.ZERO), "a gate that sends nothing");
    }

    /** The pod may be made and started late, so the gate also gets the moment that this step itself gives up at. */
    @Test
    void theStoresWorkEndsBeforeThisStepGivesUpHoweverLateTheGateStarts() {
        Duration untilTheEnd = MockUnits.shortConfig().publishWindow().minusSeconds(60 + 5);
        long earliest = Instant.now().plus(untilTheEnd).getEpochSecond();

        long until = Long.parseLong(step.withBudget(Map.of("TEST_STORE", "TEST"), Duration.ofSeconds(5))
                .get(PublishStep.STORE_UNTIL));

        assertTrue(until >= earliest && until <= Instant.now().plus(untilTheEnd).getEpochSecond(), "until " + until);
    }

    /** A permitted publisher starts days later: a link that writes the object is no business of its. */
    @Test
    void noOtherPublisherIsGivenAWayToWriteTheObject() {
        HeldMocks held = new HeldMocks(client);
        LatePod pods = new LatePod(client, MockUnits.shortConfig(), held.disk());

        for (LatePublisher kind : List.of(LatePublisher.PUSH, LatePublisher.PERMITTED)) {
            assertThrows(IllegalArgumentException.class,
                    () -> pods.create(held.unit(RUN), kind, Map.of("SPIRE_STORE_KEY", "TEST-data-key")));
        }

        assertNull(secret());
    }

    /** A gate's answer is its last lines: a log that reached its bound parks nothing, and the credential still goes. */
    @Test
    void aGateWhoseLogReachedItsBoundIsUnreadAndHandsOverNoLine() throws Exception {
        server.expect().get().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + UnitNames.gatePod(RUN)
                + "/log?pretty=false&container=" + PublisherPod.PUBLISHER + "&limitBytes=" + FinishedLog.MAX_LATE_LOG_BYTES)
                .andReturn(200, "x".repeat(FinishedLog.MAX_LATE_LOG_BYTES)).always();
        CompletableFuture<PublishEnd> gating = CompletableFuture.supplyAsync(() -> step.publish(RUN, Map.of(), lines::add));
        units.awaitPod(UnitNames.gatePod(RUN));
        units.setStatus(UnitNames.gatePod(RUN), new MockUnits.Status("Succeeded", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 0)), List.of(MockUnits.ended(PublisherPod.PUBLISHER, 0))));

        PublishEnd end = gating.get(60, TimeUnit.SECONDS);

        assertEquals(State.UNREAD, end.state(), end.reason());
        assertEquals(List.of(), lines);
        assertNull(secret(), "the credential goes whatever was read");
    }

    /** The gate's Secret holds the write credential: none is made for a build that somebody cancelled. */
    @Test
    void aCancelledBuildGetsNoGate() {
        units.markAnchorCancelled(RUN);

        assertEquals(PublishEnd.notStarted(PublishStep.CANCELLED), step.publish(RUN, Map.of(), lines::add));

        assertNull(pod(UnitNames.gatePod(RUN)));
        assertNull(secret());
    }

    @Test
    void aGateWhoseSealFailedLeavesNeitherPodNorCredential() throws Exception {
        CompletableFuture<PublishEnd> gating = CompletableFuture.supplyAsync(() -> step.publish(RUN, Map.of(), lines::add));
        units.setStatus(UnitNames.gatePod(RUN), new MockUnits.Status("Pending", null,
                List.of(MockUnits.ended(PodSupport.SEAL, UnitStart.SEAL_NOT_SEALED)), List.of()));

        assertEquals(State.NOT_STARTED, gating.get(30, TimeUnit.SECONDS).state());

        assertNull(pod(UnitNames.gatePod(RUN)));
        assertNull(secret());
    }

    /** The watchdog asks this of a unit whose worker is gone. A gate is no publication, so there is none to report. */
    @Test
    void anAbandonedUnitWithOnlyAGateHasNoPublication() {
        HeldMocks held = new HeldMocks(client);
        client.pods().inNamespace(NAMESPACE)
                .resource(PublisherPod.of(held.unit(RUN), held.disk(), LatePublisher.GATE)).create();
        client.network().v1().networkPolicies().inNamespace(NAMESPACE)
                .resource(UnitPolicies.late(held.unit(RUN), RUN, LatePublisher.GATE)).create();

        PublishEnd end = new AbandonedPublisher(client, MockUnits.shortConfig(), java.time.Clock.systemUTC())
                .read(RUN, lines::add);

        assertEquals(PublishEnd.beside(), end);
    }
}
