package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static dev.codespire.runtime.k8s.MockUnits.ended;
import static dev.codespire.runtime.k8s.MockUnits.handle;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.Finalization;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** {@code salvage} of a unit pod the cluster took away: the run lost its sandbox, its agent did not fail. */
@EnableKubernetesMockClient(crud = true)
class DisruptedSalvageTest {

    private static final String EVICTED = "Evicted";

    /** The exit of a container killed with no grace (SIGKILL). */
    private static final int KILLED = 137;

    KubernetesClient client;

    private MockUnits units;

    @BeforeEach
    void units() {
        units = new MockUnits(client);
    }

    private Finalization salvage(String runId) {
        return units.runtime().salvage(handle(runId));
    }

    private static void assertLost(Finalization finalization, String reason) {
        assertEquals(Finalization.Outcome.VANISHED, finalization.outcome(), finalization.detail());
        assertTrue(finalization.detail().contains(reason), finalization.detail());
    }

    @Test
    void anEvictedPodWhoseAgentWasKilledIsVanishedWithItsReason() {
        String runId = "TEST-run-evicted";
        units.seedUnit(runId);
        units.markUnitEnded(runId, new MockUnits.Ended("Failed", EVICTED, UnitOutcome.PUBLISHER_TERM_BEFORE_DONE, 137));

        assertLost(salvage(runId), EVICTED);
    }

    @Test
    void anEvictedPodWithNoAgentExitIsVanishedWithItsReason() {
        String runId = "TEST-run-evicted-no-exit";
        units.seedUnit(runId);
        units.setStatus(UnitNames.unitPod(runId), new MockUnits.Status("Failed", EVICTED, List.of(), List.of()));

        assertLost(salvage(runId), EVICTED);
    }

    @Test
    void anAgentThatExitedZeroWithoutDoneInADisruptedPodIsVanished() {
        String runId = "TEST-run-evicted-no-done";
        units.seedUnit(runId);
        units.markUnitEnded(runId, new MockUnits.Ended("Failed", EVICTED, UnitOutcome.PUBLISHER_TERM_BEFORE_DONE, 0));

        assertLost(salvage(runId), EVICTED);
    }

    @Test
    void anAgentThatHandedOffBeforeTheDisruptionKeepsItsResult() {
        String runId = "TEST-run-evicted-done";
        units.seedUnit(runId);
        units.markUnitEnded(runId, new MockUnits.Ended("Failed", EVICTED, 0, 0));

        assertEquals(Finalization.salvaged(0, "agent exited 0"), salvage(runId));
    }

    /** The publisher looks for DONE once a second; killed in that second, it printed nothing (artyomsv/code-spire#555). */
    @Test
    void aPublisherKilledAfterTheAgentEndedInADisruptedPodIsVanished() {
        String runId = "TEST-run-evicted-publisher-killed";
        units.seedUnit(runId);
        units.markUnitEnded(runId, new MockUnits.Ended("Failed", EVICTED, KILLED, 0));

        assertLost(salvage(runId), EVICTED);
    }

    /** The entrypoint writes DONE on every exit, so a failed agent's answer is printed too; its own exit decides. */
    @Test
    void anAgentThatFailedOnItsOwnInADisruptedPodKeepsItsExit() {
        String runId = "TEST-run-evicted-agent-failed";
        units.seedUnit(runId);
        units.markUnitEnded(runId, new MockUnits.Ended("Failed", EVICTED, KILLED, 1));

        Finalization finalization = salvage(runId);

        assertEquals(Finalization.Outcome.SALVAGED, finalization.outcome(), finalization.detail());
        assertEquals(1, finalization.exitCode());
    }

    /** A drain stops the proxy pod, and the agent's model calls fail: the operator must see the eviction too. */
    @Test
    void anAgentThatFailedOnItsOwnInADisruptedPodNamesTheDisruption() {
        String runId = "TEST-run-evicted-agent-failed-named";
        units.seedUnit(runId);
        units.markUnitEnded(runId, new MockUnits.Ended("Failed", EVICTED, KILLED, 1));

        Finalization finalization = salvage(runId);

        assertEquals(1, finalization.exitCode());
        assertTrue(finalization.detail().contains(UnitOutcome.TAKEN_AWAY + EVICTED + ")"), finalization.detail());
    }

    @Test
    void anAgentStoppedWithTermInADisruptedPodIsVanished() {
        String runId = "TEST-run-evicted-agent-termed";
        units.seedUnit(runId);
        units.markUnitEnded(runId, new MockUnits.Ended("Failed", EVICTED, KILLED, UnitOutcome.KILLED_BY_SIGTERM));

        assertLost(salvage(runId), EVICTED);
    }

    @Test
    void aPublisherKilledAfterTheAgentEndedWithNoDisruptionKeepsTheResult() {
        String runId = "TEST-run-publisher-killed";
        units.seedUnit(runId);
        units.markUnitEnded(runId, new MockUnits.Ended("Failed", null, KILLED, 0));

        assertEquals(Finalization.salvaged(0, "agent exited 0"), salvage(runId));
    }

    @Test
    void aPodDeletedDuringTheWaitKeepsTheReasonItLastShowed() throws Exception {
        String runId = "TEST-run-evicted-gone";
        units.seedUnit(runId);
        units.markAgentRunning(runId);
        client.pods().inNamespace(NAMESPACE).withName(UnitNames.unitPod(runId)).editStatus(pod -> new PodBuilder(pod)
                .editStatus().addNewCondition().withType("DisruptionTarget").withStatus("True")
                .withReason("DeletionByTaintManager").endCondition().endStatus().build());
        CompletableFuture<Finalization> salvaging = CompletableFuture.supplyAsync(() -> salvage(runId));
        // The first read is at once; the second one, two seconds later, finds no pod.
        TimeUnit.SECONDS.sleep(1);
        client.pods().inNamespace(NAMESPACE).withName(UnitNames.unitPod(runId)).withGracePeriod(0).delete();

        assertLost(salvaging.get(30, TimeUnit.SECONDS), "DeletionByTaintManager");
    }

    @Test
    void aRunningPodThatIsToBeDisruptedIsStillWaitedFor() throws Exception {
        String runId = "TEST-run-evicted-finishes";
        units.seedUnit(runId);
        units.markAgentRunning(runId);
        CompletableFuture<Finalization> salvaging = CompletableFuture.supplyAsync(() -> salvage(runId));
        TimeUnit.SECONDS.sleep(1);
        units.markUnitEnded(runId, new MockUnits.Ended("Succeeded", null, 0, 0));

        assertEquals(Finalization.salvaged(0, "agent exited 0"), salvaging.get(30, TimeUnit.SECONDS));
    }
}
