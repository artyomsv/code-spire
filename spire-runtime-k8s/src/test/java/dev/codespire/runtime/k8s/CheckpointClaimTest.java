package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaimStatusBuilder;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.api.model.VolumeMount;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/**
 * A held build that starts from another run's checkpoint: the pods' shape and the refusals. Another run's volume is
 * evidence for the clone to read; in an agent or a publisher it would be another unit's work in untrusted hands.
 */
class CheckpointClaimTest {
    private static final String RUN = PodFixtures.RUN;
    private static final String PREVIOUS = "TEST-run-previous";
    private static final String REFUSED = "kubernetes_cannot_build";
    private static final DiskHandoff DISK = new DiskHandoff(null, "test-ns", PublishSettings.DEFAULTS);
    private static final RunUnitSpec CONTINUED = TestUnits.continued(RUN, PREVIOUS);

    private final Pod unitPod = UnitPod.of(new UnitContext(CONTINUED, PodFixtures.CONFIG, PodFixtures.ANCHOR),
            PodFixtures.PROXY_IP, DISK);

    private static List<Container> everyContainerOf(Pod pod) {
        List<Container> containers = new ArrayList<>(pod.getSpec().getInitContainers());
        containers.addAll(pod.getSpec().getContainers());
        return containers;
    }

    /** The names of the containers that mount the checkpoint, and whether each mount is read-only. */
    private static List<String> mountsOfTheCheckpoint(Pod pod) {
        List<String> found = new ArrayList<>();
        for (Container container : everyContainerOf(pod)) {
            for (VolumeMount mount : container.getVolumeMounts()) {
                if (CheckpointClaim.VOLUME.equals(mount.getName())) {
                    found.add(container.getName() + " " + mount.getMountPath() + " readOnly=" + mount.getReadOnly());
                }
            }
        }
        return found;
    }

    private static String claimOf(Pod pod, String volumeName) {
        return pod.getSpec().getVolumes().stream().filter(volume -> volume.getName().equals(volumeName))
                .map(volume -> volume.getPersistentVolumeClaim().getClaimName()).findFirst().orElse(null);
    }

    @Test
    void aHeldBuildThatStartsFromACheckpointIsNotRefused() {
        assertEquals(Optional.empty(), UnitRefusals.of(CONTINUED));
    }

    @Test
    void onlyTheCloneMountsTheCheckpointAndOnlyToRead() {
        assertEquals(List.of(UnitPod.FETCH + " /checkpoint readOnly=true"), mountsOfTheCheckpoint(unitPod));
    }

    /** By the mount's own name the volume would be this unit's new and empty claim. */
    @Test
    void theCheckpointIsThePreviousRunsClaimAndTheHandoffIsThisRuns() {
        assertEquals(UnitNames.handoffClaim(PREVIOUS), claimOf(unitPod, CheckpointClaim.VOLUME));
        assertEquals(UnitNames.handoffClaim(RUN), claimOf(unitPod, "handoff"));
    }

    @Test
    void aBuildFromTheBaseHasNoCheckpointVolume() {
        Pod first = UnitPod.of(new UnitContext(TestUnits.held(RUN), PodFixtures.CONFIG, PodFixtures.ANCHOR),
                PodFixtures.PROXY_IP, DISK);

        assertEquals(null, claimOf(first, CheckpointClaim.VOLUME));
        assertEquals(Optional.empty(), CheckpointClaim.of(TestUnits.held(RUN)));
    }

    /** The scheduler places the proxy pod where the claim can be mounted; none of its proxies can read it. */
    @Test
    void theProxyPodMountsTheCheckpointInItsSealAndInNoProxy() {
        Volume claim = DISK.reader(PREVIOUS, CheckpointClaim.VOLUME);

        Pod proxy = CheckpointClaim.onTheProxyPod(ProxyPod.of(CONTINUED, PodFixtures.CONFIG, PodFixtures.ANCHOR), claim);

        assertEquals(List.of(ProxyPod.SEAL + " /checkpoint readOnly=true"), mountsOfTheCheckpoint(proxy));
        assertEquals(UnitNames.handoffClaim(PREVIOUS), claimOf(proxy, CheckpointClaim.VOLUME));
    }

    @Test
    void anotherRunsVolumeInTheAgentIsRefused() {
        List<Mount> mounts = new ArrayList<>(CONTINUED.agent().mounts());
        mounts.add(Mount.ofRun(PREVIOUS, "handoff", "/other"));
        RunUnitSpec leaking = CONTINUED.withAgent(new ContainerSpec(CONTINUED.agent().image(), CONTINUED.agent().argv(),
                CONTINUED.agent().environment(), mounts));

        assertEquals(Optional.of(REFUSED), UnitRefusals.of(leaking));
    }

    @Test
    void anotherRunsVolumeInThePublisherIsRefused() {
        RunUnitSpec held = TestUnits.held(RUN);
        RunUnitSpec leaking = held.withPublisher(new ContainerSpec(held.publisher().image(), held.publisher().argv(),
                held.publisher().environment(), List.of(Mount.ofRun(PREVIOUS, "handoff", "/handoff"))));

        assertTrue(UnitRefusals.isHeld(leaking));
        assertEquals(Optional.of(REFUSED), UnitRefusals.of(leaking));
    }

    /** The model proxy holds the model credential: a unit's own description refuses any mount in it. */
    @Test
    void theModelProxyMountsNothingSoItCannotMountACheckpoint() {
        ContainerSpec proxy = CONTINUED.modelProxy();
        ContainerSpec mounting = new ContainerSpec(proxy.image(), proxy.argv(), proxy.environment(),
                List.of(Mount.ofRun(PREVIOUS, "handoff", "/checkpoint")));

        assertThrows(IllegalArgumentException.class, () -> CONTINUED.withModelProxy(mounting));
    }

    /** The mock API server drops a deletion time given on create, so the rule is read from the claim itself. */
    @Test
    void aClaimThatIsBeingDeletedDoesNotStay() {
        PersistentVolumeClaim claim = DISK.heldClaim(PREVIOUS, PodFixtures.ANCHOR);
        assertTrue(DiskHandoff.stays(claim));

        claim.getMetadata().setDeletionTimestamp("2026-12-19T00:00:00Z");

        assertFalse(DiskHandoff.stays(claim));
    }

    /** The volume behind it is gone, as after a node with local storage was replaced: nothing can mount it again. */
    @Test
    void aClaimWhoseVolumeIsLostDoesNotStay() {
        PersistentVolumeClaim claim = DISK.heldClaim(PREVIOUS, PodFixtures.ANCHOR);
        claim.setStatus(new PersistentVolumeClaimStatusBuilder().withPhase("Bound").build());
        assertTrue(DiskHandoff.stays(claim));

        claim.setStatus(new PersistentVolumeClaimStatusBuilder().withPhase("Lost").build());

        assertFalse(DiskHandoff.stays(claim));
    }

    @Test
    void aSecondCheckpointIsRefused() {
        RunUnitSpec two = TestUnits.heldWithInitMount(RUN, Mount.ofRun(PREVIOUS, "handoff", "/checkpoint"));
        List<Mount> mounts = new ArrayList<>(two.init().mounts());
        mounts.add(Mount.ofRun("TEST-run-third", "handoff", "/other"));

        assertEquals(Optional.of(REFUSED), UnitRefusals.of(two.withInit(new ContainerSpec(two.init().image(),
                two.init().argv(), two.init().environment(), mounts))));
    }

    /** The clone reads bundles from a handoff; any other volume of another run is not a checkpoint. */
    @Test
    void anotherVolumeOfAnotherRunIsRefused() {
        assertEquals(Optional.of(REFUSED),
                UnitRefusals.of(TestUnits.heldWithInitMount(RUN, Mount.ofRun(PREVIOUS, "work", "/checkpoint"))));
    }

    /** Only a held build continues: a run that pushes at once has no checkpoint to start from. */
    @Test
    void aRunThatPushesAtOnceMayNotReadACheckpoint() {
        RunUnitSpec pushing = TestUnits.pushing(RUN);
        List<Mount> mounts = new ArrayList<>(pushing.init().mounts());
        mounts.add(Mount.ofRun(PREVIOUS, "handoff", "/checkpoint"));
        RunUnitSpec reading = pushing.withInit(new ContainerSpec(pushing.init().image(), pushing.init().argv(),
                pushing.init().environment(), mounts));

        assertFalse(UnitRefusals.isHeld(reading));
        assertEquals(Optional.of(REFUSED), UnitRefusals.of(reading));
    }
}
