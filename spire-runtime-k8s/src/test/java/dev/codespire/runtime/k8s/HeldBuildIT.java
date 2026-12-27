package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A held build on a real cluster: what only a kubelet, a storage class and a network plugin can show. The gate's pod
 * reads what the agent left on the claim; once parked the namespace holds no pod, no Secret and no policy of the unit;
 * and a runtime that never saw the build publishes it with a permit. Run with the chart's own Role, so a verb it lacks
 * fails here. The publishers are the test image's stand-ins: what a real one pushes is tested in spire-publisher.
 */
@Tag("kind")
class HeldBuildIT {
    private static final PublicationKey BINDING = new PublicationKey("c".repeat(64));

    private String namespace;
    private KubernetesClient worker;
    private KubernetesRunRuntime runtime;
    private final List<String> lines = new ArrayList<>();

    @BeforeEach
    void aWorkerWithTheChartsRole() {
        namespace = KindCluster.newNamespace("test-held");
        worker = ChartRoleIT.impersonatingTheChartRole(namespace);
        runtime = aRuntime();
    }

    @AfterEach
    void removeTheNamespace() {
        worker.close();
        ClusterUnits.deleteNamespace(namespace);
    }

    /** Each call is a runtime with nothing in its memory, as a worker that has just started. */
    private KubernetesRunRuntime aRuntime() {
        return new KubernetesRunRuntime(worker, ClusterUnits.config(namespace),
                new RegistryImageReader(java.net.http.HttpClient.newHttpClient(), null));
    }

    private static RunUnitSpec held(String runId, String agentScript) {
        RunUnitSpec unit = ClusterUnits.unit(runId, agentScript);
        return unit.withPublisher(new ContainerSpec(KindCluster.UNIT_IMAGE, List.of("spire-publish-held"),
                Map.of("TEST_WRITE", "TEST-write-credential"), unit.publisher().mounts()));
    }

    /** What the worker stores and later publishes: the same unit, with the publisher of a permit and a fresh credential. */
    private static RunUnitSpec permitted(RunUnitSpec held) {
        return held.withPublisher(new ContainerSpec(KindCluster.UNIT_IMAGE, List.of("spire-publish-permitted"),
                Map.of("TEST_WRITE", "TEST-fresh-credential"), held.publisher().mounts()));
    }

    /** A build that reached its checkpoint and was parked. */
    private RunHandle builtAndParked(RunUnitSpec unit) {
        RunHandle handle = runtime.createHeld(unit, BINDING);
        assertTrue(runtime.publicationHeld(handle));
        assertNull(publisherSecret(unit.runId()), "the write credential is in the cluster while the agent runs");
        gateAndPark(handle, lines);
        return handle;
    }

    private void gateAndPark(RunHandle handle, List<String> gateLines) {
        assertTrue(runtime.salvage(handle).salvaged());
        PublishEnd gate = runtime.publish(handle, gateLines::add);
        assertEquals(PublishEnd.ended(), gate, gateLines.toString());
        runtime.park(handle);
    }

    private Object publisherSecret(String runId) {
        return KindCluster.client().secrets().inNamespace(namespace)
                .withName(UnitNames.environmentSecret(runId, "publisher")).get();
    }

    private Object claim(String runId) {
        return KindCluster.client().persistentVolumeClaims().inNamespace(namespace)
                .withName(UnitNames.handoffClaim(runId)).get();
    }

    private Pod publisherPod(String runId) {
        return KindCluster.client().pods().inNamespace(namespace).withName(UnitNames.publisherPod(runId)).get();
    }

    /** Everything of the unit but its anchor and its claim, read as the cluster's administrator. */
    private List<String> whatIsNotParked(String runId) {
        String digest = UnitNames.digest(runId);
        KubernetesClient admin = KindCluster.client();
        List<String> left = new ArrayList<>();
        admin.pods().inNamespace(namespace).withLabel(UnitNames.UNIT_LABEL, digest).list().getItems()
                .forEach(pod -> left.add("Pod/" + pod.getMetadata().getName()));
        admin.secrets().inNamespace(namespace).withLabel(UnitNames.UNIT_LABEL, digest).list().getItems()
                .forEach(secret -> left.add("Secret/" + secret.getMetadata().getName()));
        admin.network().v1().networkPolicies().inNamespace(namespace).withLabel(UnitNames.UNIT_LABEL, digest).list()
                .getItems().forEach(policy -> left.add("NetworkPolicy/" + policy.getMetadata().getName()));
        return left;
    }

    /** The claim can be mounted again and the work on it is as it was: this is what a second gate rests on. */
    @Test
    void aSecondGateReadsTheSameWork() {
        String runId = ClusterUnits.runId();
        RunHandle handle = runtime.createHeld(held(runId, "echo TEST-work > /handoff/work; sleep 3"), BINDING);
        assertTrue(runtime.salvage(handle).salvaged());
        assertEquals(PublishEnd.ended(), runtime.publish(handle, lines::add), lines.toString());
        List<String> second = new ArrayList<>();

        assertEquals(PublishEnd.ended(), runtime.gateAgain(handle, second::add), second.toString());

        assertTrue(second.contains("TEST-command spire-publish-held"), second.toString());
        assertTrue(second.contains("TEST-handoff TEST-work"), second.toString());
        runtime.park(handle);
        assertEquals(List.of(), whatIsNotParked(runId));
    }

    @Test
    void aBuildIsGatedParkedAndThenPublishedByARuntimeThatNeverSawIt() {
        String runId = ClusterUnits.runId();
        RunUnitSpec unit = held(runId, "echo TEST-work > /handoff/work; sleep 3");

        RunHandle handle = builtAndParked(unit);

        assertTrue(lines.contains("TEST-command spire-publish-held"), lines.toString());
        assertTrue(lines.contains("TEST-arguments --agent-ended"), lines.toString());
        assertTrue(lines.contains("TEST-handoff TEST-work"), lines.toString());
        assertFalse(lines.contains("TEST-handoff-is-writable"), lines.toString());
        assertEquals(List.of(), whatIsNotParked(runId), "a parked build keeps its anchor and its claim, and nothing else");
        assertNotNull(claim(runId));
        assertNull(publisherPod(runId), "a gate is never the pod that pushes");

        KubernetesRunRuntime restarted = aRuntime();
        assertEquals(List.of(handle), restarted.discoverUnits());
        assertTrue(restarted.publicationHeld(handle));
        UUID permit = UUID.randomUUID();
        List<String> published = new ArrayList<>();

        Finalization end = restarted.publishHeld(handle, BINDING, permit, permitted(unit), published::add, () -> true);

        assertTrue(end.salvaged(), published.toString());
        assertTrue(published.contains("TEST-command spire-publish-permitted"), published.toString());
        assertTrue(published.contains("TEST-handoff TEST-work"), "the work outlived every pod of the build");
        assertTrue(published.contains("TEST-credential present"), published.toString());
        assertTrue(published.contains("TEST-dns reached"), published.toString());
        assertFalse(published.contains("TEST-handoff-is-writable"), published.toString());
        assertFalse(published.contains("TEST-arguments --agent-ended"), published.toString());
        assertNull(publisherSecret(runId), "nothing needs the write credential any more");

        String podOfThePermit = publisherPod(runId).getMetadata().getUid();
        List<String> again = new ArrayList<>();
        assertTrue(aRuntime().publishHeld(handle, BINDING, permit, permitted(unit), again::add, () -> true).salvaged());
        assertEquals(published, again, "the same pod's log");
        assertEquals(podOfThePermit, publisherPod(runId).getMetadata().getUid(), "a second pod could push a second time");

        assertThrows(IllegalStateException.class, () -> restarted.destroy(handle));
        restarted.destroyHeld(handle, BINDING);

        assertNull(claim(runId), "the disk outlived its release");
        assertEquals(List.of(), restarted.discoverUnits());
    }

    /**
     * Two build slots of one worker (artyomsv/code-spire#668): both units exist before either is read, and each build is
     * gated, parked and published with its own work.
     */
    @Test
    void twoBuildsAtOnceAreEachParkedAndPublishedWithTheirOwnWork() throws Exception {
        RunUnitSpec first = held(ClusterUnits.runId(), "echo TEST-first > /handoff/work; sleep 3");
        RunUnitSpec second = held(ClusterUnits.runId(), "echo TEST-second > /handoff/work; sleep 3");
        CountDownLatch bothExist = new CountDownLatch(2);
        try (ExecutorService slots = Executors.newFixedThreadPool(2)) {
            Future<List<String>> firstGate = slots.submit(() -> gateLinesOf(first, bothExist));
            Future<List<String>> secondGate = slots.submit(() -> gateLinesOf(second, bothExist));
            assertHandoff("TEST-first", firstGate.get(10, TimeUnit.MINUTES));
            assertHandoff("TEST-second", secondGate.get(10, TimeUnit.MINUTES));
        }

        assertParkedAndPublished(first, "TEST-first");
        assertParkedAndPublished(second, "TEST-second");
    }

    private List<String> gateLinesOf(RunUnitSpec unit, CountDownLatch bothExist) throws InterruptedException {
        RunHandle handle = runtime.createHeld(unit, BINDING);
        bothExist.countDown();
        assertTrue(bothExist.await(5, TimeUnit.MINUTES), "the other build never started");
        List<String> gateLines = new ArrayList<>();
        gateAndPark(handle, gateLines);
        return gateLines;
    }

    private void assertParkedAndPublished(RunUnitSpec unit, String work) {
        assertEquals(List.of(), whatIsNotParked(unit.runId()));
        assertNotNull(claim(unit.runId()));
        RunHandle handle = runtime.discoverUnits().stream().filter(found -> found.runId().equals(unit.runId()))
                .findFirst().orElseThrow();
        List<String> published = new ArrayList<>();
        assertTrue(runtime.publishHeld(handle, BINDING, UUID.randomUUID(), permitted(unit), published::add, () -> true)
                .salvaged(), published.toString());
        assertHandoff(work, published);
        runtime.destroyHeld(handle, BINDING);
        assertNull(claim(unit.runId()));
    }

    /** This build's work and no other. */
    private static void assertHandoff(String work, List<String> printed) {
        assertEquals(List.of("TEST-handoff " + work),
                printed.stream().filter(line -> line.startsWith("TEST-handoff TEST-")).toList(), printed.toString());
    }

    /** A watchdog sweep cancels every abandoned held unit. That must leave a parked build publishable. */
    @Test
    void aParkedBuildThatWasCancelledIsStillPublishedAndARevokedOneIsNot() {
        String runId = ClusterUnits.runId();
        RunUnitSpec unit = held(runId, "echo TEST-work > /handoff/work");
        RunHandle handle = builtAndParked(unit);
        runtime.cancel(handle);
        assertNotNull(claim(runId), "a cancel keeps the work");
        List<String> revoked = new ArrayList<>();

        Finalization refused = aRuntime().publishHeld(handle, BINDING, UUID.randomUUID(), permitted(unit), revoked::add,
                () -> false);

        assertFalse(refused.salvaged());
        assertNull(publisherPod(runId));
        assertNull(publisherSecret(runId));
        List<String> published = new ArrayList<>();

        Finalization end = aRuntime().publishHeld(handle, BINDING, UUID.randomUUID(), permitted(unit), published::add,
                () -> true);

        assertTrue(end.salvaged(), published.toString());
        assertTrue(published.contains("TEST-handoff TEST-work"), published.toString());
        runtime.destroyHeld(handle, BINDING);
        assertNull(claim(runId));
    }
}
