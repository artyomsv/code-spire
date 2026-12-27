package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.api.model.VolumeMount;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The pods of the readers of a build that a build store has: none of them may wait for a disk that is gone. */
class StoredUnitsTest {
    private static final String RUN = PodFixtures.RUN;
    private static final DiskHandoff DISK = new DiskHandoff(null, "test-ns", PodFixtures.CONFIG.publish());
    /** At most two files of the largest bundle, 256 MiB, at once; counted here and not read from the production constant. */
    private static final long TWO_BUNDLES = 2 * 256L * 1024 * 1024;

    private static List<String> claimsOf(Pod pod) {
        return pod.getSpec().getVolumes().stream().filter(volume -> volume.getPersistentVolumeClaim() != null)
                .map(volume -> volume.getPersistentVolumeClaim().getClaimName()).toList();
    }

    private static long sizeOf(Pod pod, String name) {
        Volume scratch = pod.getSpec().getVolumes().stream().filter(volume -> volume.getName().equals(name)).findFirst()
                .orElseThrow();
        assertNull(scratch.getEmptyDir().getMedium(), "a memory volume would count against the container");
        return Long.parseLong(scratch.getEmptyDir().getSizeLimit().toString());
    }

    private static Pod unitPod(RunUnitSpec spec) {
        return UnitPod.of(new UnitContext(spec, PodFixtures.CONFIG, PodFixtures.ANCHOR), PodFixtures.PROXY_IP, DISK);
    }

    @Test
    void thePublisherMountsNoClaimAndHasRoomForTheBundle() {
        RunUnitSpec stored = StoredUnits.permitted(RUN);
        Pod pod = PublisherPod.of(new UnitContext(stored, PodFixtures.CONFIG, PodFixtures.ANCHOR), DISK, LatePublisher.PERMITTED);

        assertEquals(List.of(), claimsOf(pod));
        assertEquals(List.of(PublisherPod.TMP_VOLUME), pod.getSpec().getContainers().getFirst().getVolumeMounts().stream()
                .map(VolumeMount::getName).toList());
        assertTrue(sizeOf(pod, PublisherPod.TMP_VOLUME) >= stored.diskBytes() + TWO_BUNDLES);
    }

    @Test
    void aCheckMountsOnlyItsOwnClaim() {
        VerifyUnit unit = new VerifyUnit(StoredUnits.verify(), PodFixtures.CONFIG, PodFixtures.ANCHOR);

        Pod prepare = new VerifyPods(DISK).prepare(unit, 600);

        assertEquals(List.of(VerifyNames.claim(VerifyMocks.RUN, VerifyMocks.ATTEMPT)), claimsOf(prepare));
        assertEquals(List.of(VerifyNames.WORKSPACE_VOLUME, VerifyNames.TMP_VOLUME),
                prepare.getSpec().getContainers().getFirst().getVolumeMounts().stream().map(VolumeMount::getName).toList());
    }

    @Test
    void theCloneMountsOnlyItsOwnClaimsAndItsScratchIsNobodyElses() {
        RunUnitSpec stored = StoredUnits.continued(RUN, StoredUnits.link(StoredUnits.TLS_LINK, null));

        Pod pod = unitPod(stored);

        assertEquals(List.of(UnitNames.handoffClaim(RUN)), claimsOf(pod));
        assertTrue(sizeOf(pod, UnitPod.FETCH_TMP_VOLUME) >= TWO_BUNDLES);
        for (Container container : PodFixtures.allContainers(pod)) {
            boolean isMounted = container.getVolumeMounts().stream()
                    .anyMatch(mount -> mount.getName().equals(UnitPod.FETCH_TMP_VOLUME));
            assertEquals(container.getName().equals(UnitPod.FETCH), isMounted, container.getName());
        }
        assertEquals(Optional.empty(), CheckpointClaim.of(stored), "the proxy pod mounts no checkpoint either");
        assertTrue(unitPod(TestUnits.held(RUN)).getSpec().getVolumes().stream()
                .noneMatch(volume -> volume.getName().equals(UnitPod.FETCH_TMP_VOLUME)));
    }

    @Test
    void aCloneWithAUsableLinkIsNotRefused() {
        assertEquals(Optional.empty(), refusalOf(StoredUnits.TLS_LINK, null));
        assertEquals(Optional.empty(), refusalOf(StoredUnits.TLS_LINK, "198.51.100.9"));
        assertEquals(Optional.empty(), refusalOf(StoredUnits.PLAIN_LINK, StoredUnits.ADDRESS));
    }

    /** Nothing but the address proves a store without TLS, so it must be one that the run worker checked. */
    @Test
    void aPlainLinkWithoutAPrivateIpv4AddressIsRefused() {
        for (String address : new String[] {null, "", "198.51.100.9", "127.0.0.1", "169.254.169.254", "test-store.example",
                "fd00::5", "fd00:0:0:0:0:0:0:5", "10.5"}) {
            assertEquals(Optional.of("store_link_not_usable"), refusalOf(StoredUnits.PLAIN_LINK, address), address);
        }
    }

    @Test
    void aLinkThatIsNoWebAddressIsRefused() {
        for (String link : List.of("TEST-link", "ftp://test-store.example/TEST", "https:/TEST")) {
            assertEquals(Optional.of("store_link_not_usable"), refusalOf(link, StoredUnits.ADDRESS), link);
        }
    }

    private static Optional<String> refusalOf(String link, String address) {
        return UnitRefusals.of(StoredUnits.continued(RUN, StoredUnits.link(link, address)));
    }

    @Test
    void theAgentMayHoldNothingOfTheStore() {
        RunUnitSpec held = TestUnits.held(RUN);
        for (String name : List.of("SPIRE_STORE_GET_URL", "SPIRE_STORE_KEY", "SPIRE_STORE_RUN")) {
            RunUnitSpec leaking = held.withAgent(new ContainerSpec(held.agent().image(), held.agent().argv(),
                    Map.of(name, "TEST"), held.agent().mounts()));

            assertEquals(Optional.of("store_value_on_the_agent"), UnitRefusals.of(leaking), name);
        }
    }
}
