package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.runtime.PublishEnd;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.time.Clock;
import java.time.Duration;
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

    private void publisherPod() {
        client.pods().inNamespace(NAMESPACE).resource(PublisherPod.of(
                new UnitContext(TestUnits.pushing(RUN), config, MockUnits.owner(RUN)),
                new DiskHandoff(client, NAMESPACE, config.publish()))).create();
    }

    private void status(String phase, List<ContainerStatus> inits, List<ContainerStatus> containers) {
        units.setStatus(UnitNames.publisherPod(RUN), new MockUnits.Status(phase, null, inits, containers));
    }

    private PublishEnd abandoned() {
        return abandonedAfter(Duration.ZERO);
    }

    /** The mock API server stamps a pod's creation itself, so the reader's clock moves instead. */
    private PublishEnd abandonedAfter(Duration age) {
        return new PublishStep(client, config, new DiskHandoff(client, NAMESPACE, config.publish()),
                Clock.offset(Clock.systemUTC(), age)).abandoned(RUN, lines::add);
    }

    private Duration longOverdue() {
        return config.publishWindow().plusHours(1);
    }

    @Test
    void aUnitWithNoPublisherPodHasNoPublicationOfItsOwn() {
        assertEquals(PublishEnd.beside(), abandoned());
    }

    @Test
    void aPublisherAtWorkIsRunningAndAnEndedOneIsRead() {
        publisherPod();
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
        publisherPod();
        status("Failed", List.of(MockUnits.ended(PodSupport.SEAL, UnitStart.SEAL_NOT_SEALED)), List.of());

        assertEquals(PublishEnd.notStarted(PublishStep.NEVER_RAN), abandoned());
    }

    /** An unplaced pod has no start time, so its own deadline never ends it. */
    @Test
    void aPodThatWasNeverPlacedIsNotWaitedForForEver() {
        publisherPod();
        status("Pending", List.of(), List.of());

        assertEquals(PublishEnd.notStarted(PublishStep.OVERDUE), abandonedAfter(longOverdue()));
    }

    @Test
    void aPublisherOnALostNodeMayHavePushed() {
        publisherPod();
        status("Running", SEALED, List.of(MockUnits.started(PublisherPod.PUBLISHER)));

        assertEquals(PublishEnd.unread(PublishStep.OVERDUE), abandonedAfter(longOverdue()));
    }
}
