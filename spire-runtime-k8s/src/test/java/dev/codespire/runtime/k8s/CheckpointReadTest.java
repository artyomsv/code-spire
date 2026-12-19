package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Whether a parked build's checkpoint can be read. A parked unit is found by its anchor alone, so an anchor whose
 * claim is gone is a unit with nothing to start from: a pod that asks for such a claim waits for a volume that never
 * comes. A claim that is being deleted is the same.
 */
@EnableKubernetesMockClient(crud = true)
class CheckpointReadTest {
    private static final String PREVIOUS = "TEST-run-previous";
    private static final String RUN = "TEST-run-continued";
    private static final RunHandle PARKED = MockUnits.handle(PREVIOUS);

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
    void aParkedBuildWithItsClaimCanBeRead() {
        held.seedParked(PREVIOUS);

        assertTrue(runtime.checkpointReadable(PARKED));
    }

    @Test
    void anAnchorWhoseClaimIsGoneCannotBeRead() {
        held.seedAnchor(PREVIOUS, java.util.Map.of());

        assertEquals(List.of(PARKED), runtime.discoverUnits(), "the unit is still found");
        assertFalse(runtime.checkpointReadable(PARKED));
    }

    /** A release deletes the claim while a finalizer still holds it: it is listed, and it is no checkpoint any more. */
    @Test
    void aClaimThatIsBeingDeletedCannotBeRead() {
        held.seedAnchor(PREVIOUS, java.util.Map.of());
        PersistentVolumeClaim claim = held.disk().heldClaim(PREVIOUS, MockUnits.owner(PREVIOUS));
        claim.getMetadata().setFinalizers(List.of("kubernetes.io/pvc-protection"));
        client.persistentVolumeClaims().inNamespace(HeldMocks.NAMESPACE).resource(claim).create();
        assertTrue(runtime.checkpointReadable(PARKED));

        client.persistentVolumeClaims().inNamespace(HeldMocks.NAMESPACE).withName(UnitNames.handoffClaim(PREVIOUS))
                .delete();

        assertEquals(HeldMocks.anchorAndClaim(PREVIOUS), held.left(PREVIOUS), "the claim is still listed");
        assertFalse(runtime.checkpointReadable(PARKED));
    }

    /** The scheduler must put the proxy pod, and so the unit pod, on the node that can mount the old claim. */
    @Test
    void theProxyPodOfABuildThatContinuesIsMadeWithTheCheckpoint() {
        held.seedParked(PREVIOUS);
        CompletableFuture<RunHandle> creating = CompletableFuture.supplyAsync(
                () -> runtime.createHeld(TestUnits.continued(RUN, PREVIOUS), HeldMocks.BINDING));

        Pod proxy = theProxyPodWhileItExists();

        assertEquals(List.of(UnitNames.handoffClaim(PREVIOUS)), proxy.getSpec().getVolumes().stream()
                .filter(volume -> volume.getPersistentVolumeClaim() != null)
                .map(volume -> volume.getPersistentVolumeClaim().getClaimName()).toList());
        MockUnits.failureOf(creating);
    }

    /** The create fails after its short start timeout and removes the pod, so the pod is kept the moment it is seen. */
    private Pod theProxyPodWhileItExists() {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (System.nanoTime() < deadline) {
            Pod proxy = client.pods().inNamespace(HeldMocks.NAMESPACE).withName(UnitNames.proxyPod(RUN)).get();
            if (proxy != null) {
                return proxy;
            }
            Thread.onSpinWait();
        }
        throw new AssertionError("no proxy pod was made");
    }

    /** A claim alone is no checkpoint: a unit that is not held may be torn down by an ordinary destroy at any time. */
    @Test
    void aUnitThatIsNotHeldCannotBeRead() {
        units.seedAnchor(PREVIOUS);
        held.disk().create(PREVIOUS, MockUnits.owner(PREVIOUS));

        assertFalse(runtime.checkpointReadable(PARKED));
    }

    /** The run worker asked before; the claim can go in between, and a pod must never wait for it. */
    @Test
    void aBuildWhoseCheckpointIsGoneMakesNoObject() {
        UnitNotStartedException refused = assertThrows(UnitNotStartedException.class,
                () -> runtime.createHeld(TestUnits.continued(RUN, PREVIOUS), HeldMocks.BINDING));

        assertTrue(refused.getMessage().contains(KubernetesRunRuntime.CHECKPOINT_GONE + PREVIOUS), refused.getMessage());
        assertEquals(List.of(), held.left(RUN));
    }
}
