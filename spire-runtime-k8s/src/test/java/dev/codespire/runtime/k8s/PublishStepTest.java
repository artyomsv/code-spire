package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.PublishEnd.State;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The publisher pod's life on the mock API server; the test writes the statuses a kubelet would. */
@EnableKubernetesMockClient(crud = true)
class PublishStepTest {

    private static final String RUN = "TEST-run-publish";

    private static final String NAMESPACE = MockUnits.NAMESPACE;

    KubernetesClient client;

    KubernetesMockServer server;

    private MockUnits units;

    private PublishStep step;

    private final List<String> lines = new ArrayList<>();

    @BeforeEach
    void anEndedAgent() {
        units = new MockUnits(client);
        KubernetesRuntimeConfig config = MockUnits.shortConfig();
        DiskHandoff disk = new DiskHandoff(client, NAMESPACE, config.publish());
        step = new PublishStep(client, config, disk);
        UnitContext unit = new UnitContext(TestUnits.pushing(RUN), config, MockUnits.owner(RUN));
        units.seedAnchor(RUN);
        client.pods().inNamespace(NAMESPACE).resource(UnitPod.of(unit, PodFixtures.PROXY_IP, disk)).create();
        markUnit("Succeeded");
        step.hold(unit);
    }

    private void markUnit(String phase) {
        units.setStatus(UnitNames.unitPod(RUN), new MockUnits.Status(phase, null, List.of(), List.of()));
    }

    private void markPublisherEnded(int exit, String reason) {
        units.setStatus(UnitNames.publisherPod(RUN), new MockUnits.Status(exit == 0 ? "Succeeded" : "Failed", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 0)),
                List.of(MockUnits.ended(PublisherPod.PUBLISHER, exit, reason))));
    }

    private void publisherPrints(String log) {
        server.expect().get().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + UnitNames.publisherPod(RUN)
                + "/log?pretty=false&container=" + PublisherPod.PUBLISHER + "&limitBytes=" + FinishedLog.MAX_LATE_LOG_BYTES)
                .andReturn(200, log).always();
    }

    private Object secret() {
        return client.secrets().inNamespace(NAMESPACE).withName(UnitNames.environmentSecret(RUN, "publisher")).get();
    }

    private Object pod() {
        return client.pods().inNamespace(NAMESPACE).withName(UnitNames.publisherPod(RUN)).get();
    }

    private CompletableFuture<PublishEnd> publishing() {
        return CompletableFuture.supplyAsync(() -> step.publish(RUN, Map.of(), lines::add));
    }

    @Test
    void theWholeLogIsHandedOverAndTheWriteCredentialIsDropped() throws Exception {
        publisherPrints("TEST-one\nTEST-two\n");
        CompletableFuture<PublishEnd> publishing = publishing();
        units.awaitPod(UnitNames.publisherPod(RUN));
        assertNotNull(secret(), "the pod cannot start without it");
        markPublisherEnded(0, null);

        assertEquals(State.ENDED, publishing.get(30, TimeUnit.SECONDS).state());
        assertEquals(List.of("TEST-one", "TEST-two"), lines);
        assertNull(secret(), "nothing needs it any more");
    }

    /** It may have pushed before it was killed, so its lines are handed over and its end is not called good. */
    @Test
    void aKilledPublisherIsUnreadWithItsReason() throws Exception {
        publisherPrints("TEST-one\n");
        CompletableFuture<PublishEnd> publishing = publishing();
        markPublisherEnded(137, "OOMKilled");

        PublishEnd end = publishing.get(30, TimeUnit.SECONDS);

        assertEquals(State.UNREAD, end.state());
        assertTrue(end.reason().contains("137") && end.reason().contains("OOMKilled"), end.reason());
        assertEquals(List.of("TEST-one"), lines);
    }

    /** Exit 3 says that the build store lost the build. It comes before the push, so it is an end like any other. */
    @Test
    void eachExitOfThePublisherItselfIsAnEndAndNoOther() {
        for (int own = 0; own <= 3; own++) {
            assertEquals(java.util.Optional.empty(), PublishStep.oddExit(ended(own)), "exit " + own);
        }
        for (int odd : new int[] {4, 137, 143, -1}) {
            assertTrue(PublishStep.oddExit(ended(odd)).orElseThrow().contains("exit " + odd));
        }
    }

    private static io.fabric8.kubernetes.api.model.Pod ended(int exit) {
        return new io.fabric8.kubernetes.api.model.PodBuilder().withNewStatus()
                .withContainerStatuses(MockUnits.ended(PublisherPod.PUBLISHER, exit)).endStatus().build();
    }

    /** It may have pushed, whatever is known of its end. Only the gate of a held build is made a second time. */
    @Test
    void aPublisherThatPushesIsNeverMadeAgain() throws Exception {
        publisherPrints("TEST-one\n");
        CompletableFuture<PublishEnd> publishing = publishing();
        markPublisherEnded(137, "OOMKilled");
        assertEquals(State.UNREAD, publishing.get(30, TimeUnit.SECONDS).state());

        assertEquals(PublishEnd.notStarted(PublishStep.NOT_HELD_HERE), step.publish(RUN, Map.of(), lines::add));
        assertEquals(PublishEnd.notStarted(PublishStep.NOT_HELD_HERE), step.gateAgain(RUN, lines::add));
    }

    /** Also when it was not published yet, and so is still held here. */
    @Test
    void aRunThatPushesHasNoSecondGate() {
        assertEquals(PublishEnd.notStarted(PublishStep.NOT_HELD_HERE), step.gateAgain(RUN, lines::add));

        assertNull(pod());
        assertNull(secret());
    }

    @Test
    void aFailedSealNamesItselfAndLeavesNeitherPodNorSecret() throws Exception {
        CompletableFuture<PublishEnd> publishing = publishing();
        units.setStatus(UnitNames.publisherPod(RUN), new MockUnits.Status("Pending", null,
                List.of(MockUnits.ended(PodSupport.SEAL, UnitStart.SEAL_NOT_SEALED)), List.of()));

        PublishEnd end = publishing.get(30, TimeUnit.SECONDS);

        assertEquals(State.NOT_STARTED, end.state());
        assertTrue(end.reason().contains(UnitStart.POLICY_NOT_ENFORCED), end.reason());
        assertNull(pod());
        assertNull(secret());
    }

    /**
     * The pod never starts here, which ends the step without a read of a log. Before such a read the client opens a watch and
     * closes it at once, and the mock server can block on that for a minute.
     */
    @Test
    void aPodThatCannotBeRemovedMayStillPush() throws Exception {
        server.expect().delete().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + UnitNames.publisherPod(RUN))
                .andReturn(403, new StatusBuilder().withCode(403).withReason("Forbidden").build()).always();

        PublishEnd end = publishing().get(30, TimeUnit.SECONDS);

        assertEquals(State.UNREAD, end.state());
        assertTrue(end.reason().contains("could not be removed"), end.reason());
    }

    @Test
    void aRunCancelledBeforeIsNeverPublished() {
        units.markAnchorCancelled(RUN);

        assertEquals(PublishEnd.notStarted(PublishStep.CANCELLED), step.publish(RUN, Map.of(), lines::add));
        assertNull(pod());
        assertNull(secret());
    }

    /** The cancel found no publisher pod to delete, so this step must remove the one it has just made. */
    @Test
    void aCancelDuringTheCreateTakesThePodAndTheCredentialBack() {
        KubernetesRuntimeConfig config = MockUnits.shortConfig();
        DiskHandoff cancelsMeanwhile = new DiskHandoff(client, NAMESPACE, config.publish()) {
            @Override
            public io.fabric8.kubernetes.api.model.Volume reader(String runId, String volumeName) {
                units.markAnchorCancelled(runId);
                return super.reader(runId, volumeName);
            }
        };
        PublishStep racing = new PublishStep(client, config, cancelsMeanwhile);
        racing.hold(new UnitContext(TestUnits.pushing(RUN), config, MockUnits.owner(RUN)));

        assertEquals(PublishEnd.notStarted(PublishStep.CANCELLED), racing.publish(RUN, Map.of(), lines::add));
        assertNull(pod());
        assertNull(secret());
    }

    @Test
    void anAgentThatStillRunsIsNotPublished() {
        markUnit("Running");

        assertEquals(PublishEnd.notStarted(PublishStep.AGENT_STILL_THERE), step.publish(RUN, Map.of(), lines::add));
        assertNull(secret());
    }

    @Test
    void aRunThisWorkerDoesNotHoldIsNotPublished() {
        step.forget(RUN);

        assertEquals(PublishEnd.notStarted(PublishStep.NOT_HELD_HERE), step.publish(RUN, Map.of(), lines::add));
    }

    /** The read that asks for a late cancel may take a while; a publisher at work by then may have pushed. */
    @Test
    void aCancelThatFindsThePublisherAtWorkDoesNotClaimThatNothingWasPushed() {
        KubernetesRuntimeConfig config = MockUnits.shortConfig();
        DiskHandoff disk = new DiskHandoff(client, NAMESPACE, config.publish());
        UnitContext unit = new UnitContext(TestUnits.pushing(RUN), config, MockUnits.owner(RUN));
        client.pods().inNamespace(NAMESPACE).resource(PublisherPod.of(unit, disk)).create();
        units.setStatus(UnitNames.publisherPod(RUN), new MockUnits.Status("Running", null,
                List.of(MockUnits.ended(PodSupport.SEAL, 0)), List.of(MockUnits.started(PublisherPod.PUBLISHER))));

        // The pod is there already, so the create is refused although a pod of this run exists: a lost response.
        PublishEnd end = step.publish(RUN, Map.of(), lines::add);

        assertEquals(State.UNREAD, end.state(), end.reason());
        assertNull(secret());
    }
}
