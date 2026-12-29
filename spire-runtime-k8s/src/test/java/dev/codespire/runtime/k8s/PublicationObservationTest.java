package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.Finalization;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A permit for a parked build, on the mock API server. Every test asks a runtime that was made after the unit was
 * seeded, so nothing of the build is in its memory: it is the worker that starts after a restart.
 */
@EnableKubernetesMockClient(crud = true)
class PublicationObservationTest {
    private static final String RUN = "TEST-run-permit";
    private static final String NAMESPACE = HeldMocks.NAMESPACE;
    private static final UUID PERMIT = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final String PUSHED = "{\"event\":\"pushed\",\"ref\":\"refs/heads/spire/TEST\",\"changed\":[]}";

    KubernetesClient client;
    KubernetesMockServer server;

    private HeldMocks held;
    private MockUnits units;
    private final List<String> lines = new ArrayList<>();

    @BeforeEach
    void aParkedBuild() {
        held = new HeldMocks(client);
        units = new MockUnits(client);
        held.seedParked(RUN);
    }

    @Test void recoveryReadsWithoutMarkingOrCreatingAWriter() throws Exception {
        var original = TestUnits.permitted(RUN);
        var publisher = original.publisher();
        var probe = original.withPublisher(new dev.codespire.runtime.ContainerSpec(publisher.image(), publisher.argv(),
                java.util.Map.of("SPIRE_OBSERVE_HEAD", "a".repeat(40)), publisher.mounts()));
        var runtime = units.runtime();
        runtime.publishHeld(MockUnits.handle(RUN), HeldMocks.BINDING, PERMIT, probe, lines::add);
        assertNull(pod());
        assertNull(permitOnTheAnchor());
        String name = LatePublisher.OBSERVE.podName(RUN);
        server.expect().get().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + name
                + "/log?pretty=false&container=" + PublisherPod.PUBLISHER + "&limitBytes=" + FinishedLog.MAX_LATE_LOG_BYTES)
                .andReturn(200, PUSHED + "\n").always();
        var observing = CompletableFuture.runAsync(() -> runtime.reconcileHeld(
                new dev.codespire.runtime.PublicationRuntime.Observation(MockUnits.handle(RUN), HeldMocks.BINDING, PERMIT, probe), lines::add));
        units.awaitPod(name);
        assertTrue(client.pods().inNamespace(NAMESPACE).withName(name).get().getSpec().getVolumes()
                .stream().noneMatch(volume -> volume.getPersistentVolumeClaim() != null));
        units.setStatus(name, new MockUnits.Status("Succeeded", null, List.of(MockUnits.ended(PodSupport.SEAL, 0)),
                List.of(MockUnits.ended(PublisherPod.PUBLISHER, 0, null))));
        observing.get(30, TimeUnit.SECONDS);
        assertEquals(List.of(PUSHED), lines);
        assertNull(pod());
        assertNull(permitOnTheAnchor());
    }

    @Test void parkingAfterRefusalKeepsTheSpentMarkAndOnlyTheCheckpoint() throws Exception {
        publisherPrints("""
                {"event":"failed","cause":"PUSH_REJECTED","detail":"INTERNAL"}
                """);
        var end = publishing();
        units.awaitPod(UnitNames.publisherPod(RUN));
        markEnded(1, "Error");
        assertTrue(end.get(30, TimeUnit.SECONDS).salvaged());
        var handle = MockUnits.handle(RUN);
        org.junit.jupiter.api.Assertions.assertThrows(IllegalStateException.class, () ->
                units.runtime().parkPublication(handle, new dev.codespire.runtime.PublicationKey("d".repeat(64))));
        units.runtime().parkPublication(handle, HeldMocks.BINDING);
        assertNull(secret());
        assertNull(pod());
        assertEquals(PERMIT.toString(), permitOnTheAnchor());
        assertTrue(units.runtime().publicationRetained(handle, HeldMocks.BINDING));
        publish(() -> true);
        assertNull(pod(), "the spent mark prevents a second writer");
        client.persistentVolumeClaims().inNamespace(NAMESPACE).withName(UnitNames.handoffClaim(RUN)).delete();
        assertFalse(units.runtime().publicationRetained(handle, HeldMocks.BINDING));
        assertTrue(units.runtime().publicationBound(handle, HeldMocks.BINDING));
        assertFalse(units.runtime().publicationBound(handle, new dev.codespire.runtime.PublicationKey("d".repeat(64))));
    }

    @Test void aFreshAttemptCanReplaceOnlyItsSpentMark() throws Exception {
        var anchors = new UnitAnchor(client, NAMESPACE);
        anchors.markPermit(RUN, PERMIT);
        var original = TestUnits.permitted(RUN);
        var publisher = original.publisher();
        var env = new java.util.HashMap<>(publisher.environment());
        env.put("SPIRE_REVIEW_FIX", "1");
        env.put("SPIRE_PARKED_ATTEMPT", PERMIT.toString());
        var retry = original.withPublisher(new dev.codespire.runtime.ContainerSpec(publisher.image(), publisher.argv(),
                env, publisher.mounts()));
        UUID next = UUID.randomUUID();
        publisherPrints(PUSHED + "\n");
        var end = CompletableFuture.supplyAsync(() -> units.runtime().publishHeld(MockUnits.handle(RUN),
                HeldMocks.BINDING, next, retry, lines::add));
        units.awaitPod(UnitNames.publisherPod(RUN));
        assertEquals(next.toString(), permitOnTheAnchor());
        markEnded(0, "Succeeded");
        assertTrue(end.get(30, TimeUnit.SECONDS).salvaged());
        assertThrows(IllegalStateException.class, () -> publish(() -> true));
    }

    private Finalization publish(BooleanSupplier mayStart) {
        return units.runtime().publishHeld(MockUnits.handle(RUN), HeldMocks.BINDING, PERMIT, TestUnits.permitted(RUN),
                lines::add, mayStart);
    }

    private CompletableFuture<Finalization> publishing() {
        return CompletableFuture.supplyAsync(() -> publish(() -> true));
    }

    private void publisherPrints(String log) {
        server.expect().get().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + UnitNames.publisherPod(RUN)
                + "/log?pretty=false&container=" + PublisherPod.PUBLISHER + "&limitBytes=" + FinishedLog.MAX_LATE_LOG_BYTES)
                .andReturn(200, log).always();
    }

    private void markEnded(int exit, String reason) {
        units.setStatus(UnitNames.publisherPod(RUN), new MockUnits.Status(exit == 0 ? "Succeeded" : "Failed", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 0)),
                List.of(MockUnits.ended(PublisherPod.PUBLISHER, exit, reason))));
    }

    private void markSealFailed() {
        units.setStatus(UnitNames.publisherPod(RUN), new MockUnits.Status("Pending", null,
                List.of(MockUnits.ended(PodSupport.SEAL, UnitStart.SEAL_NOT_SEALED)), List.of()));
    }

    private Object pod() {
        return client.pods().inNamespace(NAMESPACE).withName(UnitNames.publisherPod(RUN)).get();
    }

    private Secret secret() {
        return client.secrets().inNamespace(NAMESPACE).withName(UnitNames.environmentSecret(RUN, "publisher")).get();
    }

    private String permitOnTheAnchor() {
        return units.anchorOf(RUN).getMetadata().getAnnotations().get(UnitNames.PERMIT_ANNOTATION);
    }

    private boolean said(String cause) {
        return lines.stream().anyMatch(line -> line.contains("\"cause\":\"" + cause + "\""));
    }

}
