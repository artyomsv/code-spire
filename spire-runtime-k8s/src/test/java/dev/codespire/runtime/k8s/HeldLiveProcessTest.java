package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.net.HttpURLConnection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What the arm says when the watchdog asks whether a kept build still runs something. */
@EnableKubernetesMockClient(crud = true)
class HeldLiveProcessTest {
    private static final String RUN = "TEST-run-kept";
    private static final String NAMESPACE = HeldMocks.NAMESPACE;

    KubernetesClient client;
    KubernetesMockServer server;

    private HeldMocks held;
    private MockUnits units;

    @BeforeEach
    void arm() {
        held = new HeldMocks(client);
        units = new MockUnits(client);
    }

    private boolean isLive() {
        return units.runtime().hasLiveProcess(MockUnits.handle(RUN));
    }

    private void seedTheGatePod() {
        client.pods().inNamespace(NAMESPACE)
                .resource(PublisherPod.of(held.unit(RUN), held.disk(), LatePublisher.GATE)).create();
    }

    private void seedThePublisherPod() {
        client.pods().inNamespace(NAMESPACE).resource(PublisherPod.of(new UnitContext(TestUnits.permitted(RUN),
                MockUnits.shortConfig(), MockUnits.owner(RUN)), held.disk(), LatePublisher.PERMITTED)).create();
    }

    @Test
    void aParkedBuildRunsNothing() {
        held.seedParked(RUN);

        assertFalse(isLive());
    }

    @Test
    void aBuildWhosePodsAreAtWorkRunsUntilACancel() {
        held.seedBuilt(RUN);
        assertTrue(isLive());

        units.runtime().cancel(MockUnits.handle(RUN));

        assertFalse(isLive());
    }

    @Test
    void aPodThatHasEndedIsNotLive() {
        held.seedParked(RUN);
        seedTheGatePod();
        assertTrue(isLive());

        units.setStatus(UnitNames.gatePod(RUN), new MockUnits.Status("Succeeded", null, List.of(), List.of()));

        assertFalse(isLive());
    }

    /** A pod on a lost node stays listed for as long as the node is away; it was stopped once and is not named again. */
    @Test
    void aPodThatIsBeingDeletedIsNotLive() {
        StoppablePods.UnitOfRun unit = new StoppablePods.UnitOfRun(RUN, false);
        Pod atWork = PublisherPod.of(held.unit(RUN), held.disk(), LatePublisher.GATE);
        Pod leaving = new PodBuilder(atWork)
                .editMetadata().withDeletionTimestamp("1970-01-01T00:00:00Z").endMetadata().build();

        assertTrue(StoppablePods.isOneAtWork(List.of(atWork), unit));
        assertFalse(StoppablePods.isOneAtWork(List.of(leaving), unit));
    }

    /** A verify's pods carry the unit's label too, and a cancel leaves them. */
    @Test
    void aRunningPodThatACancelLeavesIsNotLive() {
        Pod gate = PublisherPod.of(held.unit(RUN), held.disk(), LatePublisher.GATE);
        Pod checks = new PodBuilder(gate).editMetadata().withName(UnitNames.anchor(RUN) + "-TEST-verify").endMetadata().build();

        assertFalse(StoppablePods.isOneAtWork(List.of(checks), new StoppablePods.UnitOfRun(RUN, false)));
    }

    /** A cancel leaves this pod, so the watchdog must not say that it stopped it. */
    @Test
    void thePublisherOfAPermitIsNotCounted() {
        held.seedAnchor(RUN, Map.of(UnitNames.PERMIT_ANNOTATION, "00000000-0000-4000-8000-000000000002"));
        seedThePublisherPod();
        assertFalse(isLive());

        seedTheGatePod();
        assertTrue(isLive(), "a pod of the build that a cancel does stop");
    }

    @Test
    void aReadTheApiServerRefusesIsNoAnswer() {
        server.expect().get().withPath("/api/v1/namespaces/" + NAMESPACE + "/configmaps/" + UnitNames.anchor(RUN))
                .andReturn(HttpURLConnection.HTTP_FORBIDDEN, "TEST forbidden").always();

        assertThrows(RuntimeCallFailedException.class, this::isLive);
    }
}
