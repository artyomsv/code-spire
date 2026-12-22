package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EnterpriseEnvironment;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.Mount;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.UnitNotStartedException;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * A build that starts from a parked build's checkpoint, on a real cluster: what only a kubelet and a storage class can
 * show. The second unit's clone reads the claim that the first unit's agent wrote, while its proxy pod holds the same
 * claim so both land on one node; it cannot write there. Run with the chart's own Role, which lists claims and cannot
 * get one. The clone is the test image's shell: the real import of the bundles is tested in spire-publisher.
 */
@Tag("kind")
class ContinuedBuildIT {
    private static final PublicationKey FIRST_BINDING = new PublicationKey("c".repeat(64));
    private static final PublicationKey SECOND_BINDING = new PublicationKey("d".repeat(64));

    /** Tries to write to the checkpoint, then hands what it read there to the agent. */
    private static final String READS_THE_CHECKPOINT = "if echo TEST > /checkpoint/probe 2>/dev/null;"
            + " then echo TEST-checkpoint-is-writable > /work/start; else cat /checkpoint/work > /work/start; fi; "
            + ClusterUnits.CLOSING_FETCH;

    private String namespace;
    private KubernetesClient worker;
    private KubernetesRunRuntime runtime;

    @BeforeEach
    void aWorkerWithTheChartsRole() {
        namespace = KindCluster.newNamespace("test-continued");
        worker = ChartRoleIT.impersonatingTheChartRole(namespace);
        runtime = new KubernetesRunRuntime(worker, ClusterUnits.config(namespace),
                new RegistryImageReader(java.net.http.HttpClient.newHttpClient(), null));
    }

    @AfterEach
    void removeTheNamespace() {
        worker.close();
        ClusterUnits.deleteNamespace(namespace);
    }

    /** A held build whose clone reads the handoff that {@code previousRun} kept and passes it on as its own work. */
    private static RunUnitSpec startingFrom(String previousRun) {
        RunUnitSpec unit = ClusterUnits.held(ClusterUnits.runId(), "cat /work/start > /handoff/work; sleep 3");
        List<Mount> mounts = new ArrayList<>(unit.init().mounts());
        mounts.add(Mount.ofRun(previousRun, "handoff", "/checkpoint"));
        return unit.withInit(new ContainerSpec(unit.init().image(), List.of(READS_THE_CHECKPOINT),
                unit.init().environment(), mounts, ClusterUnits.SHELL));
    }

    /** A build that reached its checkpoint and was parked. @return what its gate printed */
    private List<String> builtAndParked(RunUnitSpec unit, PublicationKey binding) {
        List<String> lines = new ArrayList<>();
        RunHandle handle = runtime.createHeld(unit, binding);
        assertTrue(runtime.salvage(handle).salvaged());
        assertEquals(PublishEnd.ended(), runtime.publish(handle, lines::add), lines.toString());
        runtime.park(handle);
        return lines;
    }

    private Object claim(String runId) {
        return KindCluster.client().persistentVolumeClaims().inNamespace(namespace)
                .withName(UnitNames.handoffClaim(runId)).get();
    }

    @Test
    void aSecondBuildReadsTheFirstBuildsCheckpointAndOutlivesIt() {
        RunUnitSpec first = ClusterUnits.held(ClusterUnits.runId(), "echo TEST-step-one > /handoff/work; sleep 3");
        builtAndParked(first, FIRST_BINDING);
        RunHandle parked = new RunHandle(first.runId(), UnitNames.anchor(first.runId()));
        assertTrue(runtime.checkpointReadable(parked), "read with the chart's Role");
        RunUnitSpec second = startingFrom(first.runId());

        List<String> gate = builtAndParked(second, SECOND_BINDING);

        assertTrue(gate.contains("TEST-handoff TEST-step-one"), "the clone read the first build's work: " + gate);
        assertFalse(gate.contains("TEST-handoff TEST-checkpoint-is-writable"), gate.toString());
        assertNotNull(claim(first.runId()), "a build that starts from a checkpoint never removes it");

        // What the run worker does once the second build is ready: the build it replaced is released.
        runtime.destroyHeld(parked, FIRST_BINDING);
        assertNull(claim(first.runId()));
        assertFalse(runtime.checkpointReadable(parked));
        List<String> published = new ArrayList<>();
        RunHandle held = new RunHandle(second.runId(), UnitNames.anchor(second.runId()));

        Finalization end = runtime.publishHeld(held, SECOND_BINDING, UUID.randomUUID(), ClusterUnits.permitted(second),
                published::add, () -> true);

        assertTrue(end.salvaged(), published.toString());
        assertTrue(published.contains("TEST-handoff TEST-step-one"), "its own claim holds the whole chain: " + published);
        runtime.destroyHeld(held, SECOND_BINDING);
        assertEquals(List.of(), runtime.discoverUnits());
    }

    /** One check that would run for an hour. */
    private static VerifyUnitSpec sleepingCheck(String runId, UUID attempt) {
        List<Mount> tree = List.of(Mount.writable(VerifyUnitSpec.VOLUME_PREFIX + attempt, VerifyUnitSpec.WORKSPACE_PATH));
        List<Mount> prepared = new ArrayList<>(tree);
        prepared.add(Mount.readOnly(VerifyUnitSpec.HANDOFF, "/handoff"));
        return new VerifyUnitSpec(runId, attempt,
                new ContainerSpec(KindCluster.UNIT_IMAGE, List.of("spire-verify-prepare"),
                        Map.of("TEST_CLONE", "TEST-clone-credential"), prepared),
                List.of(new ContainerSpec(KindCluster.UNIT_IMAGE, List.of("sleep 3600"), Map.of(), tree, ClusterUnits.SHELL)),
                EnterpriseEnvironment.NONE, 256L << 20, 500_000_000L, 256L << 20, Duration.ofMinutes(10));
    }

    private static boolean isChecking(Pod pod) {
        return pod != null && VerifyReport.statusOf(pod, VerifyNames.check(0))
                .map(status -> status.getState().getRunning() != null).orElse(false);
    }

    /**
     * A retry that arrives while the build is still being checked: the run worker removes the check until it is over, and
     * the retry's own pods can then mount the claim. The clusters have one node, so this shows the order and the mount,
     * not a disk that moves from another node.
     */
    @Test
    void aBuildStartsFromACheckpointWhoseLiveCheckWasRemoved() throws Exception {
        RunUnitSpec first = ClusterUnits.held(ClusterUnits.runId(), "echo TEST-step-one > /handoff/work; sleep 3");
        builtAndParked(first, FIRST_BINDING);
        RunHandle parked = new RunHandle(first.runId(), UnitNames.anchor(first.runId()));
        UUID attempt = UUID.randomUUID();
        CompletableFuture<VerifyRun> checking = CompletableFuture.supplyAsync(
                () -> runtime.verifyHeld(parked, FIRST_BINDING, sleepingCheck(first.runId(), attempt), () -> true));
        KindCluster.client().pods().inNamespace(namespace).withName(VerifyNames.checksPod(first.runId(), attempt))
                .waitUntilCondition(ContinuedBuildIT::isChecking, 3, TimeUnit.MINUTES);
        assertFalse(checking.isDone(), "the check must be at work when it is removed");

        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(3);
        while (!checking.isDone() && System.nanoTime() < deadline) {
            runtime.removeVerify(parked, attempt);
            Thread.sleep(1000);
        }
        VerifyRun removed = checking.get(1, TimeUnit.SECONDS);
        runtime.removeVerify(parked, attempt);

        assertEquals(1, removed.checks().size(), removed.toString());
        assertNotEquals(Integer.valueOf(0), removed.checks().getFirst().exitCode(), "a check that was removed never passed");

        assertEquals(List.of(), new VerifyObjects(KindCluster.client(), namespace).listed(first.runId(), null));
        List<String> gate = builtAndParked(startingFrom(first.runId()), SECOND_BINDING);
        assertTrue(gate.contains("TEST-handoff TEST-step-one"), "the clone read the first build's work: " + gate);
    }

    /** A pod that asks for a claim that is gone would wait until the start timeout; nothing is made instead. */
    @Test
    void aBuildWhoseCheckpointIsGoneMakesNoObject() {
        RunUnitSpec orphan = startingFrom(ClusterUnits.runId());

        UnitNotStartedException refused = assertThrows(UnitNotStartedException.class,
                () -> runtime.createHeld(orphan, SECOND_BINDING));

        assertTrue(refused.getMessage().contains(KubernetesRunRuntime.CHECKPOINT_GONE), refused.getMessage());
        assertEquals(List.of(), runtime.discoverUnits());
        assertNull(claim(orphan.runId()));
    }
}
