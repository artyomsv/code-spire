package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Whether a parked build's checkpoint can be read. A parked unit is found by its anchor alone, so an anchor whose
 * claim is gone, or is going, is a unit with nothing to start from: a pod that asks for such a claim waits for a
 * volume that never comes.
 */
@EnableKubernetesMockClient(crud = true)
class CheckpointReadTest {
    private static final String PREVIOUS = "TEST-run-previous";
    private static final String RUN = "TEST-run-continued";
    private static final String NAMESPACE = HeldMocks.NAMESPACE;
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

    @Test
    void aClaimThatIsBeingDeletedCannotBeRead() {
        held.seedAnchor(PREVIOUS, java.util.Map.of());
        PersistentVolumeClaim going = held.disk().heldClaim(PREVIOUS, MockUnits.owner(PREVIOUS));
        going.getMetadata().setFinalizers(List.of("kubernetes.io/pvc-protection"));
        going.getMetadata().setDeletionTimestamp("2026-12-19T00:00:00Z");
        client.persistentVolumeClaims().inNamespace(NAMESPACE).resource(going).create();

        assertFalse(runtime.checkpointReadable(PARKED));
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
