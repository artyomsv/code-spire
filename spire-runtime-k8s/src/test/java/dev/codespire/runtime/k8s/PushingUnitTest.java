package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.PersistentVolumeClaim;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.Quantity;
import io.fabric8.kubernetes.api.model.Volume;
import io.fabric8.kubernetes.api.model.VolumeMount;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The objects of a unit that pushes: the agent's pod, the claim between, and the publisher's pod. */
class PushingUnitTest {

    private static final String RUN = PodFixtures.RUN;

    private static final DiskHandoff DISK = new DiskHandoff(null, "test-ns", PublishSettings.DEFAULTS);

    private static final UnitContext UNIT =
            new UnitContext(TestUnits.pushing(RUN), PodFixtures.CONFIG, PodFixtures.ANCHOR);

    private final Pod unitPod = UnitPod.of(UNIT, PodFixtures.PROXY_IP, DISK);

    private final Pod publisherPod = PublisherPod.of(UNIT, DISK);

    private static Volume volume(Pod pod, String name) {
        return pod.getSpec().getVolumes().stream().filter(v -> v.getName().equals(name)).findFirst().orElseThrow();
    }

    private static VolumeMount mount(Container container, String volume) {
        return container.getVolumeMounts().stream().filter(m -> m.getName().equals(volume)).findFirst().orElseThrow();
    }

    /** With the publisher in it, the agent's pod would need a way to the forge, and the write credential. */
    @Test
    void theAgentsPodHasNoPublisherAndItsHandoffIsTheClaim() {
        List<String> inits = unitPod.getSpec().getInitContainers().stream().map(Container::getName).toList();

        assertEquals(List.of(UnitPod.SEAL, UnitPod.FETCH, UnitPod.FETCH_CLOSED), inits);
        assertEquals(UnitNames.handoffClaim(RUN),
                volume(unitPod, "handoff").getPersistentVolumeClaim().getClaimName());
        assertNull(volume(unitPod, "work").getPersistentVolumeClaim(), "only the handoff outlives the pod");
        assertEquals(1001L, unitPod.getSpec().getSecurityContext().getFsGroup());
    }

    @Test
    void theWriteCredentialIsNotAmongTheUnitsSecrets() {
        String publisher = UnitNames.environmentSecret(RUN, "publisher");

        assertFalse(UnitSecrets.of(UNIT.spec(), UNIT.config(), UNIT.anchor()).stream()
                .anyMatch(secret -> secret.getMetadata().getName().equals(publisher)));
        assertEquals(publisher, UnitSecrets.publisher(UNIT).getMetadata().getName());
        assertTrue(UnitSecrets.publisher(UNIT).getData().containsKey("TEST_WRITE"));
    }

    @Test
    void thePublisherPodIsSealedReadsTheHandoffAndKnowsTheAgentEnded() {
        Container publisher = publisherPod.getSpec().getContainers().getFirst();

        assertEquals(List.of(PodSupport.SEAL),
                publisherPod.getSpec().getInitContainers().stream().map(Container::getName).toList());
        assertEquals(List.of("spire-publish", "--agent-ended"), publisher.getArgs());
        assertTrue(mount(publisher, "handoff").getReadOnly());
        assertEquals(UnitNames.handoffClaim(RUN),
                volume(publisherPod, "handoff").getPersistentVolumeClaim().getClaimName());
        assertEquals(1001L, publisherPod.getSpec().getSecurityContext().getFsGroup());
        assertEquals(PodFixtures.CONFIG.publishWindow().toSeconds(), publisherPod.getSpec().getActiveDeadlineSeconds());
        assertEquals(new Quantity("2Gi"), publisher.getResources().getLimits().get("memory"));
    }

    /** The label that opens a way to the forge must never be on the agent's pod. */
    @Test
    void thePublishersPolicySelectsItsOwnPodOnly() {
        NetworkPolicy policy = UnitPolicies.publisher(RUN, PodFixtures.CONFIG, PodFixtures.ANCHOR);

        assertEquals(publisherPod.getMetadata().getLabels(), policy.getSpec().getPodSelector().getMatchLabels());
        assertFalse(unitPod.getMetadata().getLabels().equals(policy.getSpec().getPodSelector().getMatchLabels()));
        assertEquals(List.of("Ingress", "Egress"), policy.getSpec().getPolicyTypes());
        assertTrue(policy.getSpec().getIngress() == null || policy.getSpec().getIngress().isEmpty());
        assertEquals(2, policy.getSpec().getEgress().size(), "DNS and public addresses");
    }

    @Test
    void theClaimIsTheRunsOwnAndLeavesTheClassToTheClusterUnlessOneIsNamed() {
        PersistentVolumeClaim claim = DISK.claim(RUN, PodFixtures.ANCHOR);

        assertEquals(List.of("ReadWriteOnce"), claim.getSpec().getAccessModes());
        assertEquals(new Quantity("2Gi"), claim.getSpec().getResources().getRequests().get("storage"));
        assertNull(claim.getSpec().getStorageClassName(), "an empty string would mean no class at all");
        assertEquals(UnitNames.digest(RUN), claim.getMetadata().getLabels().get(UnitNames.UNIT_LABEL));
        assertEquals(List.of(PodFixtures.ANCHOR), claim.getMetadata().getOwnerReferences());

        DiskHandoff named = new DiskHandoff(null, "test-ns",
                new PublishSettings("3Gi", "TEST-class", Duration.ofSeconds(1)));
        assertEquals("TEST-class", named.claim(RUN, PodFixtures.ANCHOR).getSpec().getStorageClassName());
    }

    @Test
    void aDiskWithNoSizeOrAPublicationWithNoTimeIsRefused() {
        for (String size : List.of("", "0", "TEST-size", "-1Gi")) {
            assertThrows(IllegalArgumentException.class,
                    () -> new PublishSettings(size, "", Duration.ofSeconds(1)), size);
        }
        assertThrows(IllegalArgumentException.class, () -> new PublishSettings("2Gi", "", Duration.ZERO));
    }
}
