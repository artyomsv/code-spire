package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.Finalization;
import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * What a worker that died in the middle of a publication leaves behind, on the mock API server: a credential with no
 * pod, a pod of the build that has not ended, and the order of the permit's mark and its pod.
 */
@EnableKubernetesMockClient(crud = true)
class HeldPermitLeftoversTest {
    private static final String RUN = "TEST-run-leftover";
    private static final String NAMESPACE = HeldMocks.NAMESPACE;
    private static final UUID PERMIT = UUID.fromString("00000000-0000-4000-8000-000000000002");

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

    private UnitContext permitted() {
        return new UnitContext(TestUnits.permitted(RUN), MockUnits.shortConfig(), MockUnits.owner(RUN));
    }

    private Finalization publish() {
        return units.runtime().publishHeld(MockUnits.handle(RUN), HeldMocks.BINDING, PERMIT, TestUnits.permitted(RUN),
                lines::add, () -> true);
    }

    private void markThePermit() {
        client.configMaps().inNamespace(NAMESPACE).withName(UnitNames.anchor(RUN)).edit(anchor ->
                new ConfigMapBuilder(anchor).editMetadata()
                        .addToAnnotations(UnitNames.PERMIT_ANNOTATION, PERMIT.toString()).endMetadata().build());
    }

    private void seedThePublisherSecret() {
        client.secrets().inNamespace(NAMESPACE).resource(UnitSecrets.publisher(permitted())).create();
    }

    private void seedThePublisherPod() {
        client.pods().inNamespace(NAMESPACE)
                .resource(PublisherPod.of(permitted(), held.disk(), LatePublisher.PERMITTED)).create();
    }

    private void publisherEnded() {
        units.setStatus(UnitNames.publisherPod(RUN), new MockUnits.Status("Succeeded", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 0)), List.of(MockUnits.ended(PublisherPod.PUBLISHER, 0))));
    }

    private Object pod(String name) {
        return client.pods().inNamespace(NAMESPACE).withName(name).get();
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

    /** The worker died after it made the Secret and before it made the pod. The next call ends the publication. */
    @Test
    void aPermitWhosePodWasNeverMadeLeavesNoCredentialBehind() {
        markThePermit();
        seedThePublisherSecret();

        assertTrue(publish().salvaged(), "final: no second pod for a permit that was marked");

        assertTrue(said(PublicationEnds.UNKNOWN), lines.toString());
        assertNull(secret(), "the write credential stayed in the cluster with no pod to use it");
        assertNull(pod(UnitNames.publisherPod(RUN)));
    }

    /**
     * The mark is what stops a second pod, so it must be on the anchor before the pod is asked for. Here the pod's
     * create is refused (the name is taken by a pod that has run), and the mark must be there all the same.
     */
    @Test
    void theMarkIsWrittenBeforeThePodIsAskedFor() {
        seedThePublisherPod();
        publisherEnded();

        assertTrue(publish().salvaged(), "a pod that has run may have pushed, so this end is final");

        assertEquals(PERMIT.toString(), permitOnTheAnchor(), "the pod was asked for before the permit was marked");
        assertTrue(said(PublicationEnds.UNKNOWN), lines.toString());
    }

    /** A parked build has no pod. One that still runs could go on writing to the claim the publisher reads. */
    @Test
    void aPermitIsNotStartedWhileAPodOfTheBuildHasNotEnded() {
        client.pods().inNamespace(NAMESPACE)
                .resource(PublisherPod.of(held.unit(RUN), held.disk(), LatePublisher.GATE)).create();

        Finalization end = publish();

        assertFalse(end.salvaged(), "not final: the permit is tried again once the build's pods are gone");
        // The reason tells this refusal from a publisher that was made and then never started.
        assertEquals(HeldPublication.BUILD_NOT_ENDED, end.detail());
        assertNull(pod(UnitNames.publisherPod(RUN)));
        assertNull(secret());
        assertNull(permitOnTheAnchor());
        assertNotNull(pod(UnitNames.gatePod(RUN)), "a permit removes nothing of the build");
    }

    /** The watchdog cancels every abandoned held unit at each sweep: an ended publisher keeps its log, not its Secret. */
    @Test
    void aCancelTakesTheCredentialOfAPublisherThatHasEndedAndKeepsItsPod() {
        markThePermit();
        seedThePublisherSecret();
        seedThePublisherPod();
        publisherEnded();

        units.runtime().cancel(MockUnits.handle(RUN));

        assertNull(secret());
        assertNotNull(pod(UnitNames.publisherPod(RUN)), "its log is the one record of whether it pushed");
    }

    @Test
    void aCancelTakesTheCredentialOfAPermitThatHasNoPod() {
        markThePermit();
        seedThePublisherSecret();

        units.runtime().cancel(MockUnits.handle(RUN));

        assertNull(secret());
    }
}
