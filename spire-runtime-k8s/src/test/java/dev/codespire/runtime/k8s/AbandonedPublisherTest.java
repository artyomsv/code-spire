package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.runtime.PublishEnd;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What the watchdog is told about a publisher pod whose worker is gone. */
@EnableKubernetesMockClient(crud = true)
class AbandonedPublisherTest {

    private static final String RUN = "TEST-run-abandoned-publisher";

    private static final String NAMESPACE = MockUnits.NAMESPACE;

    private static final List<ContainerStatus> SEALED = List.of(MockUnits.ended(PodSupport.SEAL, 0));

    KubernetesClient client;

    KubernetesMockServer server;

    private final KubernetesRuntimeConfig config = MockUnits.shortConfig();

    private final List<String> lines = new ArrayList<>();

    private MockUnits units;

    @BeforeEach
    void units() {
        units = new MockUnits(client);
    }

    private void publisherPodMadeAt(Instant created) {
        Pod pod = PublisherPod.of(new UnitContext(TestUnits.pushing(RUN), config, MockUnits.owner(RUN)),
                new DiskHandoff(client, NAMESPACE, config.publish()));
        client.pods().inNamespace(NAMESPACE).resource(new PodBuilder(pod).editMetadata()
                .withCreationTimestamp(created.toString()).endMetadata().build()).create();
    }

    private void status(String phase, List<ContainerStatus> inits, List<ContainerStatus> containers) {
        units.setStatus(UnitNames.publisherPod(RUN), new MockUnits.Status(phase, null, inits, containers));
    }

    private PublishEnd abandoned() {
        return new PublishStep(client, config, new DiskHandoff(client, NAMESPACE, config.publish()))
                .abandoned(RUN, lines::add);
    }

    private Instant longAgo() {
        return Instant.now().minus(config.publishWindow()).minusSeconds(3600);
    }

    @Test
    void aUnitWithNoPublisherPodHasNoPublicationOfItsOwn() {
        assertEquals(PublishEnd.beside(), abandoned());
    }

    @Test
    void aPublisherAtWorkIsRunningAndAnEndedOneIsRead() {
        publisherPodMadeAt(Instant.now());
        status("Running", SEALED, List.of(MockUnits.started(PublisherPod.PUBLISHER)));
        assertEquals(PublishEnd.running(), abandoned());

        server.expect().get().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + UnitNames.publisherPod(RUN)
                + "/log?pretty=false&container=" + PublisherPod.PUBLISHER + "&limitBytes=" + FinishedLog.MAX_LOG_BYTES)
                .andReturn(200, "TEST-pushed\n").always();
        status("Succeeded", SEALED, List.of(MockUnits.ended(PublisherPod.PUBLISHER, 0)));

        assertEquals(PublishEnd.ended(), abandoned());
        assertEquals(List.of("TEST-pushed"), lines);
    }

    /** It has no log to read, and asking for one fails on every sweep. */
    @Test
    void aPodWhoseSealFailedNeverRanItsPublisher() {
        publisherPodMadeAt(Instant.now());
        status("Failed", List.of(MockUnits.ended(PodSupport.SEAL, UnitStart.SEAL_NOT_SEALED)), List.of());

        assertEquals(PublishEnd.notStarted(PublishStep.NEVER_RAN), abandoned());
    }

    /** An unplaced pod has no start time, so its own deadline never ends it. */
    @Test
    void aPodThatWasNeverPlacedIsNotWaitedForForEver() {
        publisherPodMadeAt(longAgo());
        status("Pending", List.of(), List.of());

        assertEquals(PublishEnd.notStarted(PublishStep.OVERDUE), abandoned());
    }

    @Test
    void aPublisherOnALostNodeMayHavePushed() {
        publisherPodMadeAt(longAgo());
        status("Running", SEALED, List.of(MockUnits.started(PublisherPod.PUBLISHER)));

        assertEquals(PublishEnd.unread(PublishStep.OVERDUE), abandoned());
    }
}
