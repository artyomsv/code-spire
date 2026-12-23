package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.fabric8.kubernetes.api.model.Container;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** The objects of a held build: the agent's pod and the claim, then the gate's pod, and with a permit the publisher's. */
class HeldUnitTest {
    private static final String RUN = PodFixtures.RUN;
    private static final DiskHandoff DISK = new DiskHandoff(null, "test-ns", PublishSettings.DEFAULTS);
    private static final UnitContext UNIT = new UnitContext(TestUnits.held(RUN), PodFixtures.CONFIG, PodFixtures.ANCHOR);

    private final Pod gate = PublisherPod.of(UNIT, DISK, LatePublisher.GATE);

    @Test
    void aHeldBuildIsAcceptedAndWritesToTheClaimAsARunThatPushesDoes() {
        assertEquals(Optional.empty(), UnitRefusals.of(UNIT.spec()));
        assertTrue(UnitRefusals.isHeld(UNIT.spec()));
        assertTrue(UnitRefusals.writesToTheClaim(UNIT.spec()));
        assertTrue(UnitRefusals.writesToTheClaim(TestUnits.pushing(RUN)));
        assertFalse(UnitRefusals.isHeld(TestUnits.pushing(RUN)));
        assertFalse(UnitRefusals.writesToTheClaim(TestUnits.proxiedReview(RUN)));
    }

    /** With the gate in it, the agent's pod would need a way to the forge, and the write credential. */
    @Test
    void theAgentsPodHasNoPublisherAndItsHandoffIsTheClaim() {
        Pod unitPod = UnitPod.of(UNIT, PodFixtures.PROXY_IP, DISK);

        assertEquals(List.of(UnitPod.SEAL, UnitPod.FETCH, UnitPod.FETCH_CLOSED),
                unitPod.getSpec().getInitContainers().stream().map(Container::getName).toList());
        assertEquals(UnitNames.handoffClaim(RUN), unitPod.getSpec().getVolumes().stream()
                .filter(volume -> volume.getName().equals("handoff")).findFirst().orElseThrow()
                .getPersistentVolumeClaim().getClaimName());
    }

    @Test
    void theWriteCredentialIsNotAmongTheUnitsSecrets() {
        String publisher = UnitNames.environmentSecret(RUN, "publisher");

        assertFalse(UnitSecrets.of(UNIT.spec(), UNIT.config(), UNIT.anchor()).stream()
                .anyMatch(secret -> secret.getMetadata().getName().equals(publisher)));
    }

    @Test
    void theClaimOfAHeldBuildSaysSoAndAnyOtherDoesNot() {
        assertEquals(DiskHandoff.HELD, DISK.heldClaim(RUN, PodFixtures.ANCHOR).getMetadata().getLabels()
                .get(UnitNames.HOLD_KEY));
        assertEquals(UnitNames.digest(RUN), DISK.heldClaim(RUN, PodFixtures.ANCHOR).getMetadata().getLabels()
                .get(UnitNames.UNIT_LABEL));
        assertNull(DISK.claim(RUN, PodFixtures.ANCHOR).getMetadata().getLabels().get(UnitNames.HOLD_KEY));
    }

    @Test
    void theGateFollowsAHeldBuildAndThePushFollowsAnyOtherUnitThatWrites() {
        assertEquals(LatePublisher.GATE, LatePublisher.after(UNIT.spec()));
        assertEquals(LatePublisher.PUSH, LatePublisher.after(TestUnits.pushing(RUN)));
    }

    @Test
    void theGatePodIsSealedReadsTheHandoffAndRunsTheHeldPublisherAfterTheAgent() {
        Container publisher = gate.getSpec().getContainers().getFirst();

        assertEquals(UnitNames.gatePod(RUN), gate.getMetadata().getName());
        assertNotEquals(UnitNames.publisherPod(RUN), gate.getMetadata().getName(),
                "a gate must never be taken for a publication");
        assertEquals(List.of(PodSupport.SEAL),
                gate.getSpec().getInitContainers().stream().map(Container::getName).toList());
        assertEquals(List.of("spire-publish-held", "--agent-ended"), publisher.getArgs());
        assertTrue(publisher.getVolumeMounts().stream().filter(mount -> mount.getName().equals("handoff"))
                .findFirst().orElseThrow().getReadOnly());
        assertEquals(PodFixtures.CONFIG.publishWindow().toSeconds(), gate.getSpec().getActiveDeadlineSeconds());
    }

    /**
     * A pod over its disk limit is evicted with its answer. The need is counted here from the largest bundle, 256 MiB, and
     * not read from the production constant. The proof: its copy, the rebuilt pack, and as much again for what git adds to
     * a pack. The upload: its copy and the encrypted one, which is a little longer.
     */
    @Test
    void theGateHasRoomForWhatAStoreNeedsAndNoOtherPublisherGetsMore() {
        long bundle = 256L * 1024 * 1024;
        long proof = 4 * bundle;
        long upload = bundle + bundle + 257 * 16 + 40;
        long room = scratchOf(gate) - UNIT.spec().diskBytes();

        assertTrue(room >= proof, "the proof has " + room);
        assertTrue(room >= upload, "the upload has " + room);
        assertEquals(UNIT.spec().diskBytes(), scratchOf(PublisherPod.of(UNIT, DISK, LatePublisher.PERMITTED)));
    }

    private static long scratchOf(Pod pod) {
        return Long.parseLong(pod.getSpec().getVolumes().stream()
                .filter(volume -> volume.getName().equals(PublisherPod.TMP_VOLUME)).findFirst().orElseThrow()
                .getEmptyDir().getSizeLimit().toString());
    }

    /** The label that opens a way to the forge must be on the gate's pod only. */
    @Test
    void theGatesPolicySelectsItsOwnPodOnly() {
        NetworkPolicy policy = UnitPolicies.late(UNIT, RUN, LatePublisher.GATE);

        assertEquals(UnitNames.gatePod(RUN) + "-policy", policy.getMetadata().getName());
        assertEquals(gate.getMetadata().getLabels(), policy.getSpec().getPodSelector().getMatchLabels());
        assertNotEquals(UnitPod.of(UNIT, PodFixtures.PROXY_IP, DISK).getMetadata().getLabels(),
                policy.getSpec().getPodSelector().getMatchLabels());
        assertEquals(List.of("Ingress", "Egress"), policy.getSpec().getPolicyTypes());
    }

    /** It is told nothing about the agent: the unit was parked long ago, and it pushes the head the permit names. */
    @Test
    void thePermittedPublisherHasThePublishersPodNameAndItsOwnCommandAlone() {
        UnitContext permitted = new UnitContext(TestUnits.permitted(RUN), PodFixtures.CONFIG, PodFixtures.ANCHOR);
        Pod pod = PublisherPod.of(permitted, DISK, LatePublisher.PERMITTED);

        assertEquals(UnitNames.publisherPod(RUN), pod.getMetadata().getName());
        assertEquals(List.of("spire-publish-permitted"), pod.getSpec().getContainers().getFirst().getArgs());
        assertEquals(UnitNames.publisherPolicy(RUN),
                UnitPolicies.late(permitted, RUN, LatePublisher.PERMITTED).getMetadata().getName());
        assertEquals("TEST-fresh-credential", new String(java.util.Base64.getDecoder().decode(
                UnitSecrets.publisher(permitted).getData().get("TEST_WRITE")), java.nio.charset.StandardCharsets.UTF_8));
    }
}
