package dev.codespire.runtime.k8s;

import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static dev.codespire.runtime.k8s.MockUnits.ended;
import static dev.codespire.runtime.k8s.MockUnits.handle;
import static dev.codespire.runtime.k8s.MockUnits.owner;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** {@code salvage} against the fabric8 mock API server ({@link MockUnits}): how a unit pod's end is read. */
@EnableKubernetesMockClient(crud = true)
class SalvageTest {

    KubernetesClient client;

    KubernetesMockServer server;

    private MockUnits units;

    @BeforeEach
    void units() {
        units = new MockUnits(client);
    }

    private Finalization salvage(String runId) {
        return units.runtime().salvage(handle(runId));
    }

    @Test
    void salvageMapsTheAgentsExitCode() {
        String runId = "TEST-run-exit-3";
        units.seedUnit(runId);
        units.markUnitEnded(runId, new MockUnits.Ended("Failed", null, 0, 3));

        assertEquals(Finalization.salvaged(3, "agent exited 3"), salvage(runId));
    }

    @Test
    void anAgentThatFailedBeforeDoneIsSalvagedWithItsCode() {
        // As on Docker: the agent's own failure is the run's outcome, and its cause is kept.
        String runId = "TEST-run-killed";
        units.seedUnit(runId);
        units.setStatus(UnitNames.unitPod(runId), new MockUnits.Status("Failed", null,
                List.of(ended(UnitPod.SEAL, 0), ended(UnitPod.FETCH, 0), ended(UnitPod.FETCH_CLOSED, 0),
                        ended(UnitPod.PUBLISHER, UnitOutcome.PUBLISHER_TERM_BEFORE_DONE)),
                List.of(ended(UnitPod.AGENT, 137, "OOMKilled"))));

        assertEquals(Finalization.salvaged(137, "agent exited 137 (OOMKilled); the publisher was stopped before DONE"),
                salvage(runId));
    }

    @Test
    void anAgentThatExitedZeroWithoutDoneIsFaulted() {
        String runId = "TEST-run-no-done";
        units.seedUnit(runId);
        units.markUnitEnded(runId, new MockUnits.Ended("Succeeded", null, UnitOutcome.PUBLISHER_TERM_BEFORE_DONE, 0));

        assertEquals(Finalization.faulted("the publisher was stopped before the agent wrote DONE; agent exited 0"),
                salvage(runId));
    }

    @Test
    void aReadErrorWhileWaitingIsRetried() {
        String runId = "TEST-run-api-blip";
        units.seedUnit(runId);
        units.markUnitEnded(runId, new MockUnits.Ended("Succeeded", null, 0, 0));
        server.expect().get().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + UnitNames.unitPod(runId))
                .andReturn(500, "TEST error").once();

        assertEquals(Finalization.salvaged(0, "agent exited 0"), salvage(runId),
                "one failed read ended a review that was still running");
    }

    @Test
    void aPodThatCannotBeReadIsNamedByTheAnswersCodeNotTheClientsMessage() {
        // A 403, which the client does not retry; the wait is the init timeout before the pod was ever read.
        String runId = "TEST-run-unreadable";
        units.seedUnit(runId);
        server.expect().get().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + UnitNames.unitPod(runId))
                .andReturn(403, new StatusBuilder().withCode(403).withReason("Forbidden")
                        .withMessage("TEST-raw-status-message").build())
                .always();
        UnitSalvage salvage = new UnitSalvage(client, MockUnits.shortConfig(), Duration.ZERO);

        Finalization finalization = salvage.salvage(runId);

        assertEquals(Finalization.Outcome.FAULTED, finalization.outcome(), finalization.detail());
        assertTrue(finalization.detail().endsWith("the API server answered 403 (Forbidden)"), finalization.detail());
        assertFalse(finalization.detail().contains("TEST-raw-status-message"), finalization.detail());
        assertFalse(finalization.detail().contains("http"), finalization.detail());
    }

    @Test
    void theSalvageWaitIsThePodsDeadlinePlusTheDrainWindow() {
        // From the pod this arm made, not from the anchor: an anchor that cannot be read must not shorten it.
        String runId = "TEST-run-wait";
        RunUnitSpec spec = TestUnits.proxiedReview(runId);
        UnitSalvage salvage = new UnitSalvage(client, PodFixtures.CONFIG, KubernetesRunRuntime.DRAIN_WINDOW);

        Duration wait = salvage.waitFor(UnitPod.of(new UnitContext(spec, PodFixtures.CONFIG, owner(runId)),
                PodFixtures.PROXY_IP));

        Duration podDeadline = Duration.ofSeconds(UnitPod.deadlineSeconds(spec, PodFixtures.CONFIG));
        assertEquals(podDeadline.plus(KubernetesRunRuntime.DRAIN_WINDOW), wait);
    }

    @Test
    void aPodPastItsDeadlineOverran() {
        String runId = "TEST-run-overran";
        units.seedUnit(runId);
        units.markUnitEnded(runId, new MockUnits.Ended("Failed", UnitOutcome.DEADLINE_EXCEEDED,
                UnitOutcome.PUBLISHER_TERM_BEFORE_DONE, 137));

        Finalization finalization = salvage(runId);

        assertEquals(Finalization.Outcome.OVERRAN, finalization.outcome(), finalization.detail());
    }

    @Test
    void aMissingPodVanished() {
        String runId = "TEST-run-no-pod";
        units.seedAnchor(runId);

        Finalization finalization = salvage(runId);

        assertEquals(Finalization.Outcome.VANISHED, finalization.outcome(), finalization.detail());
    }

    @Test
    void aFailedProxyPodIsNamedInTheOutcome() {
        String runId = "TEST-run-proxy-evicted";
        units.seedUnit(runId);
        units.setStatus(UnitNames.proxyPod(runId), new MockUnits.Status("Failed", "Evicted", List.of(), List.of()));
        units.markUnitEnded(runId, new MockUnits.Ended("Failed", null, 0, 1));

        Finalization finalization = salvage(runId);

        assertEquals(1, finalization.exitCode());
        assertTrue(finalization.detail().contains(UnitNames.proxyPod(runId) + " failed (Evicted)"),
                finalization.detail());
    }

    @Test
    void salvageDeletesNothing() {
        String runId = "TEST-run-salvage-keeps";
        units.seedUnit(runId);
        units.markUnitEnded(runId, new MockUnits.Ended("Succeeded", null, 0, 0));
        int before = units.objectsOf(runId).size();

        salvage(runId);

        assertEquals(before, units.objectsOf(runId).size());
    }
}
