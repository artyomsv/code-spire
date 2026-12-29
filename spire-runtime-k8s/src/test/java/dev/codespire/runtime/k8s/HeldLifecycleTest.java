package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaimBuilder;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A held unit between its build and its release, on the mock API server: found, parked, cancelled, removed. */
@EnableKubernetesMockClient(crud = true)
class HeldLifecycleTest {
    private static final String RUN = "TEST-run-held";
    private static final String NAMESPACE = HeldMocks.NAMESPACE;
    private static final RunHandle HANDLE = MockUnits.handle(RUN);

    KubernetesClient client;
    KubernetesMockServer server;

    private HeldMocks held;
    private MockUnits units;
    private KubernetesRunRuntime runtime;

    @BeforeEach
    void arm() {
        held = new HeldMocks(client);
        units = new MockUnits(client);
        runtime = units.runtime();
    }

    @Test
    void theAnchorCarriesTheBindingFromItsFirstMoment() {
        new UnitAnchor(client, NAMESPACE).create(TestUnits.held(RUN), HeldMocks.BINDING);

        assertEquals(HeldMocks.BINDING.value(),
                units.anchorOf(RUN).getMetadata().getAnnotations().get(UnitNames.HOLD_KEY));
        assertTrue(runtime.publicationHeld(HANDLE));
    }

    @Test
    void aUnitWithNoHoldAndAUnitThatIsGoneAreNotHeld() {
        assertFalse(runtime.publicationHeld(HANDLE), "no anchor");
        units.seedAnchor(RUN);

        assertFalse(runtime.publicationHeld(HANDLE), "an anchor with no hold");
    }

    /** Presence, not validity: a hold nobody can match keeps the work, and permits neither a release nor a publication. */
    @Test
    void aDamagedHoldStillHoldsAndMatchesNoBinding() {
        units.seedAnchor(RUN);
        client.configMaps().inNamespace(NAMESPACE).withName(UnitNames.anchor(RUN)).edit(anchor ->
                new io.fabric8.kubernetes.api.model.ConfigMapBuilder(anchor).editMetadata()
                        .addToAnnotations(UnitNames.HOLD_KEY, "TEST-damaged").endMetadata().build());

        assertTrue(runtime.publicationHeld(HANDLE));
        assertThrows(IllegalStateException.class, () -> runtime.destroy(HANDLE));
        assertThrows(IllegalStateException.class, () -> runtime.destroyHeld(HANDLE, HeldMocks.BINDING));
        assertNotNull(units.anchorOf(RUN));
    }

    @Test
    void anOrdinaryDestroyRefusesAHeldUnitAndRemovesNothing() {
        held.seedBuilt(RUN);
        List<String> before = held.left(RUN);

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> runtime.destroy(HANDLE));

        assertTrue(refused.getMessage().startsWith(HeldUnits.HELD), refused.getMessage());
        assertEquals(before, held.left(RUN));
    }

    @Test
    void parkLeavesTheAnchorAndTheClaimAndNothingElse() {
        held.seedBuilt(RUN);

        runtime.park(HANDLE);

        assertEquals(HeldMocks.anchorAndClaim(RUN), held.left(RUN));
        assertTrue(runtime.publicationHeld(HANDLE));
    }

    /** A unit that keeps a credential is not held, so the build must not be called ready. */
    @Test
    void parkFailsWhenASecretCannotBeDeleted() {
        held.seedBuilt(RUN);
        server.expect().delete().withPath("/api/v1/namespaces/" + NAMESPACE + "/secrets/"
                + UnitNames.environmentSecret(RUN, "agent"))
                .andReturn(403, new StatusBuilder().withCode(403).withReason("Forbidden").build()).always();

        RuntimeCallFailedException failed = assertThrows(RuntimeCallFailedException.class, () -> runtime.park(HANDLE));

        assertTrue(failed.getMessage().contains("park of run " + RUN), failed.getMessage());
    }

    @Test
    void onlyTheRightBindingReleasesAndThenTheClaimIsGoneToo() {
        held.seedParked(RUN);

        assertThrows(IllegalStateException.class,
                () -> runtime.destroyHeld(HANDLE, new PublicationKey("d".repeat(64))));
        assertEquals(HeldMocks.anchorAndClaim(RUN), held.left(RUN));

        runtime.destroyHeld(HANDLE, HeldMocks.BINDING);

        assertEquals(List.of(), held.left(RUN));
        assertFalse(runtime.publicationHeld(HANDLE));
    }

    /** Two workers' retention passes can choose one build: the second finds nothing that carries its binding. */
    @Test
    void aSecondReleaseOfTheSameUnitDoesNoHarm() {
        held.seedParked(RUN);
        held.seedParked("TEST-run-other");
        runtime.destroyHeld(HANDLE, HeldMocks.BINDING);

        assertThrows(IllegalStateException.class, () -> units.runtime().destroyHeld(HANDLE, HeldMocks.BINDING));

        assertFalse(runtime.publicationHeld(HANDLE), "a caller asks this next, and records the release");
        assertEquals(List.of(), held.left(RUN));
        assertEquals(HeldMocks.anchorAndClaim("TEST-run-other"), held.left("TEST-run-other"));
    }

    // ---- the disk of a build that a build store has

    private void seedTheClaimOfACheck() {
        client.persistentVolumeClaims().inNamespace(NAMESPACE).resource(new PersistentVolumeClaimBuilder(
                held.disk().claim(RUN, MockUnits.owner(RUN))).editMetadata().withName("test-claim-of-a-check")
                .withLabels(UnitNames.labels(RUN, VerifyNames.CLAIM_ROLE)).endMetadata().build()).create();
    }

    /** The credential of a check is found through the check's own claim, so that one stays. */
    @Test
    void onlyTheBuildsOwnDiskIsFreedAndTheUnitIsStillHeld() {
        held.seedParked(RUN);
        seedTheClaimOfACheck();
        assertTrue(runtime.dropsKeptWork());

        assertTrue(runtime.dropKeptWork(HANDLE, HeldMocks.BINDING));

        assertEquals(List.of("ConfigMap/" + UnitNames.anchor(RUN), "PersistentVolumeClaim/test-claim-of-a-check"),
                held.left(RUN));
        assertTrue(runtime.publicationHeld(HANDLE));
        assertFalse(runtime.checkpointReadable(HANDLE));
        assertTrue(runtime.dropKeptWork(HANDLE, HeldMocks.BINDING), "a caller that died asks again");
    }

    @Test
    void anotherBindingFreesNoDisk() {
        held.seedParked(RUN);

        assertThrows(IllegalStateException.class, () -> runtime.dropKeptWork(HANDLE, new PublicationKey("d".repeat(64))));

        assertEquals(HeldMocks.anchorAndClaim(RUN), held.left(RUN));
    }

    /** The cluster removes it when it can. A claim that nobody deletes is not gone. */
    @Test
    void aClaimThatIsGoingCountsAsGone() {
        held.seedAnchor(RUN, Map.of());
        PersistentVolumeClaim claim = held.disk().heldClaim(RUN, MockUnits.owner(RUN));
        claim.getMetadata().setFinalizers(List.of("kubernetes.io/pvc-protection"));
        client.persistentVolumeClaims().inNamespace(NAMESPACE).resource(claim).create();

        assertTrue(runtime.dropKeptWork(HANDLE, HeldMocks.BINDING));

        assertEquals(HeldMocks.anchorAndClaim(RUN), held.left(RUN), "it is still listed");
    }

    /** Else the drop is recorded and nobody asks for the disk again. */
    @Test
    void aDiskThatIsStillThereAfterAnAcceptedDeleteIsNotCalledGone() {
        held.seedParked(RUN);
        server.expect().delete().withPath("/api/v1/namespaces/" + NAMESPACE + "/persistentvolumeclaims/"
                + UnitNames.handoffClaim(RUN))
                .andReturn(200, new StatusBuilder().withStatus("Success").withNewDetails().endDetails().build()).always();

        assertFalse(runtime.dropKeptWork(HANDLE, HeldMocks.BINDING));

        assertTrue(runtime.checkpointReadable(HANDLE));
    }

    @Test
    void aDiskThatTheClusterDoesNotRemoveIsNotCalledGone() {
        held.seedParked(RUN);
        server.expect().delete().withPath("/api/v1/namespaces/" + NAMESPACE + "/persistentvolumeclaims/"
                + UnitNames.handoffClaim(RUN))
                .andReturn(403, new StatusBuilder().withCode(403).withReason("Forbidden").build()).always();

        assertThrows(RuntimeCallFailedException.class, () -> runtime.dropKeptWork(HANDLE, HeldMocks.BINDING));

        assertTrue(runtime.checkpointReadable(HANDLE));
    }

    /** A cancel stops a build: the agent's pod, the proxy's, the gate's and every credential. The work stays. */
    @Test
    void aCancelTakesTheGateAndItsCredentialAndKeepsTheAnchorAndTheClaim() {
        held.seedBuilt(RUN);

        runtime.cancel(HANDLE);

        assertNull(client.pods().inNamespace(NAMESPACE).withName(UnitNames.gatePod(RUN)).get());
        assertNull(client.secrets().inNamespace(NAMESPACE).withName(UnitNames.environmentSecret(RUN, "publisher")).get());
        assertTrue(held.left(RUN).containsAll(HeldMocks.anchorAndClaim(RUN)), held.left(RUN).toString());
        assertEquals(List.of(), units.podsOf(RUN));
    }

    /**
     * The watchdog cancels every abandoned held unit at each sweep. A publisher pod of a permit must outlive that: its
     * log is the one record of whether a worker that died meanwhile had pushed.
     */
    @Test
    void aCancelLeavesThePublisherOfAPermitAndItsCredential() {
        held.seedAnchor(RUN, Map.of(UnitNames.PERMIT_ANNOTATION, "TEST-permit"));
        UnitContext permitted = new UnitContext(TestUnits.permitted(RUN), MockUnits.shortConfig(), MockUnits.owner(RUN));
        client.secrets().inNamespace(NAMESPACE).resource(UnitSecrets.publisher(permitted)).create();
        client.pods().inNamespace(NAMESPACE)
                .resource(PublisherPod.of(permitted, held.disk(), LatePublisher.PERMITTED)).create();

        runtime.cancel(HANDLE);

        assertNotNull(client.pods().inNamespace(NAMESPACE).withName(UnitNames.publisherPod(RUN)).get());
        assertNotNull(client.secrets().inNamespace(NAMESPACE)
                .withName(UnitNames.environmentSecret(RUN, "publisher")).get());
        assertEquals(UnitTeardown.CANCELLED,
                units.anchorOf(RUN).getMetadata().getAnnotations().get(UnitTeardown.CANCELLED_ANNOTATION));
    }

    @Test
    void explicitRevocationStopsARetryingPublisherEvenAfterAWatchdogSweep() {
        held.seedAnchor(RUN, Map.of(UnitNames.PERMIT_ANNOTATION, "TEST-permit"));
        var spec = TestUnits.permitted(RUN);
        var publisher = spec.publisher();
        var repair = spec.withPublisher(new dev.codespire.runtime.ContainerSpec(publisher.image(), publisher.argv(),
                Map.of("SPIRE_REVIEW_FIX", "1"), publisher.mounts()));
        var unit = new UnitContext(repair, MockUnits.shortConfig(), MockUnits.owner(RUN));
        client.secrets().inNamespace(NAMESPACE).resource(UnitSecrets.publisher(unit)).create();
        client.pods().inNamespace(NAMESPACE).resource(PublisherPod.of(unit, held.disk(), LatePublisher.PERMITTED)).create();

        runtime.cancel(HANDLE);
        assertNotNull(client.pods().inNamespace(NAMESPACE).withName(UnitNames.publisherPod(RUN)).get());
        runtime.cancelRequested(HANDLE);
        assertNull(client.pods().inNamespace(NAMESPACE).withName(UnitNames.publisherPod(RUN)).get());
        assertNull(client.secrets().inNamespace(NAMESPACE).withName(UnitNames.environmentSecret(RUN, "publisher")).get());
    }

    /** With no permit on the anchor the same pod is a run's publisher, and a cancel stops it as before. */
    @Test
    void aCancelStillTakesThePublisherOfARunWithNoPermit() {
        units.seedAnchor(RUN);
        UnitContext pushing = new UnitContext(TestUnits.pushing(RUN), MockUnits.shortConfig(), MockUnits.owner(RUN));
        client.secrets().inNamespace(NAMESPACE).resource(UnitSecrets.publisher(pushing)).create();
        client.pods().inNamespace(NAMESPACE).resource(PublisherPod.of(pushing, held.disk())).create();

        runtime.cancel(HANDLE);

        assertNull(client.pods().inNamespace(NAMESPACE).withName(UnitNames.publisherPod(RUN)).get());
        assertNull(client.secrets().inNamespace(NAMESPACE).withName(UnitNames.environmentSecret(RUN, "publisher")).get());
    }

    /** Its create reads the cancel mark between its steps, so a cancel must set the mark for any unit. */
    @Test
    void aCancelReachesAUnitThatIsStillBeingCreated() {
        assertTrue(runtime.cancelsWhileCreating(HANDLE));
    }
}
