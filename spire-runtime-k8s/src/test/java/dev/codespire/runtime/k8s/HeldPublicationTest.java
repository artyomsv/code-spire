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
class HeldPublicationTest {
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
        var observing = CompletableFuture.runAsync(() -> runtime.reconcileHeld(MockUnits.handle(RUN),
                HeldMocks.BINDING, PERMIT, probe, lines::add));
        units.awaitPod(name);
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
        units.runtime().park(handle);
        assertNull(secret());
        assertNull(pod());
        assertEquals(PERMIT.toString(), permitOnTheAnchor());
        assertTrue(units.runtime().publicationRetained(handle, HeldMocks.BINDING));
        publish(() -> true);
        assertNull(pod(), "the spent mark prevents a second writer");
        client.persistentVolumeClaims().inNamespace(NAMESPACE).withName(UnitNames.handoffClaim(RUN)).delete();
        assertFalse(units.runtime().publicationRetained(handle, HeldMocks.BINDING));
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

    @Test
    void aWorkerThatNeverSawTheBuildPublishesItAndOnlyThePublishersCredentialIsMade() throws Exception {
        publisherPrints(PUSHED + "\n");
        CompletableFuture<Finalization> publishing = publishing();
        units.awaitPod(UnitNames.publisherPod(RUN));

        assertEquals(PERMIT.toString(), permitOnTheAnchor(), "the mark is there before the pod can push");
        assertEquals(List.of(UnitNames.environmentSecret(RUN, "publisher")),
                units.secretsOf(RUN).stream().map(made -> made.getMetadata().getName()).toList(),
                "the stored unit still carries the agent's and the proxies' environments");
        assertEquals(units.anchorOf(RUN).getMetadata().getUid(), ((io.fabric8.kubernetes.api.model.Pod) pod())
                .getMetadata().getOwnerReferences().getFirst().getUid(), "owned by the anchor that was read");
        markEnded(0, null);

        assertTrue(publishing.get(30, TimeUnit.SECONDS).salvaged());
        assertEquals(List.of(PUSHED), lines);
        assertNull(secret(), "nothing needs it any more");
    }

    /** The first call's worker died; the next one reads the pod that exists. A second pod could push a second time. */
    @Test
    void aRepeatedPermitObservesThePodAndMakesNone() throws Exception {
        publisherPrints(PUSHED + "\n");
        CompletableFuture<Finalization> first = publishing();
        units.awaitPod(UnitNames.publisherPod(RUN));
        markEnded(0, null);
        first.get(30, TimeUnit.SECONDS);
        String uid = ((io.fabric8.kubernetes.api.model.Pod) pod()).getMetadata().getUid();
        lines.clear();

        assertTrue(publish(() -> true).salvaged());

        assertEquals(List.of(PUSHED), lines);
        assertEquals(uid, ((io.fabric8.kubernetes.api.model.Pod) pod()).getMetadata().getUid());
    }

    @Test
    void aPodThatIsGoneWithItsMarkIsAnEndNobodyKnowsAndNoSecondPodIsMade() {
        client.configMaps().inNamespace(NAMESPACE).withName(UnitNames.anchor(RUN)).edit(anchor ->
                new io.fabric8.kubernetes.api.model.ConfigMapBuilder(anchor).editMetadata()
                        .addToAnnotations(UnitNames.PERMIT_ANNOTATION, PERMIT.toString()).endMetadata().build());

        assertTrue(publish(() -> true).salvaged(), "final: the worker's recovery must not try again");

        assertTrue(said(PublicationEnds.UNKNOWN), lines.toString());
        assertNull(pod());
    }

    @Test
    void anotherPermitThanTheOneOnTheAnchorIsRefused() {
        client.configMaps().inNamespace(NAMESPACE).withName(UnitNames.anchor(RUN)).edit(anchor ->
                new io.fabric8.kubernetes.api.model.ConfigMapBuilder(anchor).editMetadata()
                        .addToAnnotations(UnitNames.PERMIT_ANNOTATION, "TEST-other-permit").endMetadata().build());

        assertThrows(IllegalStateException.class, () -> publish(() -> true));
        assertNull(pod());
    }

    @Test
    void anotherBindingThanTheUnitsIsRefused() {
        assertThrows(IllegalStateException.class, () -> units.runtime().publishHeld(MockUnits.handle(RUN),
                new dev.codespire.runtime.PublicationKey("d".repeat(64)), PERMIT, TestUnits.permitted(RUN), lines::add,
                () -> true));
        assertNull(pod());
    }

    @Test
    void aRevokedBuildGetsNoPodNoCredentialAndNoMark() {
        Finalization end = publish(() -> false);

        assertFalse(end.salvaged());
        assertTrue(said(PublicationEnds.CANCELLED), lines.toString());
        assertNull(pod());
        assertNull(secret());
        assertNull(permitOnTheAnchor());
    }

    /** The revoke found no pod to stop, so this call takes back the one it has just made. */
    @Test
    void aRevokeBetweenTheTwoAnswersWithdrawsThePod() {
        boolean[] asked = {false};
        BooleanSupplier onceThenRevoked = () -> {
            boolean first = !asked[0];
            asked[0] = true;
            return first;
        };

        Finalization end = publish(onceThenRevoked);

        assertFalse(end.salvaged());
        assertTrue(said(PublicationEnds.CANCELLED), lines.toString());
        assertNull(pod());
        assertNull(secret());
    }

    /** The watchdog marks every abandoned held unit at each sweep, so a mark says nothing about a parked build. */
    @Test
    void aCancelMarkOnTheAnchorDoesNotStopAPublication() throws Exception {
        units.markAnchorCancelled(RUN);
        publisherPrints(PUSHED + "\n");
        CompletableFuture<Finalization> publishing = publishing();
        units.awaitPod(UnitNames.publisherPod(RUN));
        markEnded(0, null);

        assertTrue(publishing.get(30, TimeUnit.SECONDS).salvaged());
        assertEquals(List.of(PUSHED), lines);
    }

    @Test
    void aPublisherThatNeverStartedLeavesThePermitFreeAndTheNextTryMakesANewPod() throws Exception {
        CompletableFuture<Finalization> first = publishing();
        markSealFailed();

        assertFalse(first.get(30, TimeUnit.SECONDS).salvaged(), "not final: nothing ran, so nothing was pushed");
        assertNull(pod());
        assertNull(secret());
        assertNull(permitOnTheAnchor());

        publisherPrints(PUSHED + "\n");
        CompletableFuture<Finalization> second = publishing();
        units.awaitPod(UnitNames.publisherPod(RUN));
        assertNotNull(secret(), "made again although the policy of the first try is still there");
        markEnded(0, null);

        assertTrue(second.get(30, TimeUnit.SECONDS).salvaged());
        assertEquals(List.of(PUSHED), lines);
    }

    /** It may have pushed before it was killed: its lines are handed over, and then the end is named as not known. */
    @Test
    void aKilledPublisherIsFinalWithItsLinesAndTheUnknownEndAfterThem() throws Exception {
        publisherPrints(PUSHED + "\n");
        CompletableFuture<Finalization> publishing = publishing();
        markEnded(137, "OOMKilled");

        assertTrue(publishing.get(30, TimeUnit.SECONDS).salvaged());
        assertEquals(PUSHED, lines.getFirst());
        assertTrue(lines.getLast().contains(PublicationEnds.UNKNOWN), lines.toString());
    }

    @Test
    void aClaimThatIsGoneEndsThePublicationByNameAndMakesNothing() {
        client.persistentVolumeClaims().inNamespace(NAMESPACE).withName(UnitNames.handoffClaim(RUN)).delete();

        assertTrue(publish(() -> true).salvaged(), "final: no later try can read work that is gone");

        assertTrue(said(PublicationEnds.HANDOFF_LOST), lines.toString());
        assertNull(pod());
        assertNull(permitOnTheAnchor());
    }

    @Test
    void aClaimThatLostItsVolumeEndsThePublicationByName() {
        client.persistentVolumeClaims().inNamespace(NAMESPACE).withName(UnitNames.handoffClaim(RUN)).editStatus(claim ->
                new io.fabric8.kubernetes.api.model.PersistentVolumeClaimBuilder(claim)
                        .withNewStatus().withPhase("Lost").endStatus().build());

        assertTrue(publish(() -> true).salvaged());

        assertTrue(said(PublicationEnds.HANDOFF_LOST), lines.toString());
        assertNull(pod());
    }

    /** A disk on a node that is gone: the claim stays bound, and the scheduler never places the pod. */
    @Test
    void aPodThatIsNeverPlacedForItsVolumeEndsThePublicationByNameAndIsNotTriedForEver() throws Exception {
        CompletableFuture<Finalization> publishing = publishing();
        units.awaitPod(UnitNames.publisherPod(RUN));
        client.pods().inNamespace(NAMESPACE).withName(UnitNames.publisherPod(RUN)).editStatus(pod ->
                new io.fabric8.kubernetes.api.model.PodBuilder(pod).withNewStatus().withPhase("Pending")
                        .addNewCondition().withType("PodScheduled").withStatus("False").withReason("Unschedulable")
                        .withMessage("0/3 nodes are available: 3 node(s) had volume node affinity conflict.")
                        .endCondition().endStatus().build());

        assertTrue(publishing.get(60, TimeUnit.SECONDS).salvaged());

        assertTrue(said(PublicationEnds.HANDOFF_LOST), lines.toString());
        assertNull(pod());
    }

    @Test
    void thePermitIsWrittenOnTheAnchorAndClearedThereAndTheHoldStays() {
        UnitAnchor anchors = new UnitAnchor(client, NAMESPACE);
        anchors.markPermit(RUN, PERMIT);

        assertEquals(PERMIT.toString(), permitOnTheAnchor());
        anchors.clearPermit(RUN);

        assertNull(permitOnTheAnchor());
        assertTrue(units.runtime().publicationHeld(MockUnits.handle(RUN)), "the hold stays when the permit is cleared");
    }
}
