package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static dev.codespire.runtime.k8s.MockUnits.handle;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;

import dev.codespire.runtime.Finalization;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A unit whose worker is gone: the watchdog's sweep must not wait for its agent's wall clock. */
@EnableKubernetesMockClient(crud = true)
class AbandonedUnitTest {

    private static final Duration AT_ONCE = Duration.ofSeconds(5);

    KubernetesClient client;

    KubernetesMockServer server;

    private MockUnits units;

    @BeforeEach
    void units() {
        units = new MockUnits(client);
    }

    private Finalization salvageAbandoned(String runId) {
        KubernetesRunRuntime runtime = units.runtime();
        return assertTimeoutPreemptively(AT_ONCE, () -> runtime.salvageAbandoned(handle(runId)));
    }

    @Test
    void aRunningAbandonedAgentIsStoppedAtOnce() {
        String runId = "TEST-run-abandoned";
        units.seedUnit(runId);
        units.markAgentRunning(runId);

        Finalization finalization = salvageAbandoned(runId);

        assertEquals(Finalization.vanished(UnitSalvage.STOPPED_WITH_NO_WORKER), finalization);
        assertEquals(List.of(), units.podsOf(runId), "the agent may still spend");
        assertEquals(List.of(), units.secretsOf(runId), "a credential was left");
        assertNotNull(units.anchorOf(runId), "the anchor stays for destroy");
    }

    @Test
    void anEndedAbandonedUnitKeepsItsExit() {
        String runId = "TEST-run-abandoned-ended";
        units.seedUnit(runId);
        units.markUnitEnded(runId, new MockUnits.Ended("Failed", null, 0, 3));

        assertEquals(Finalization.salvaged(3, "agent exited 3"), salvageAbandoned(runId));
    }

    @Test
    void aMissingPodVanished() {
        String runId = "TEST-run-abandoned-no-pod";
        units.seedAnchor(runId);

        assertEquals(Finalization.Outcome.VANISHED, salvageAbandoned(runId).outcome());
    }

    @Test
    void anUnreadablePodIsFaultedAndNothingIsDeleted() {
        String runId = "TEST-run-abandoned-unreadable";
        units.seedUnit(runId);
        int before = units.objectsOf(runId).size();
        server.expect().get().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + UnitNames.unitPod(runId))
                .andReturn(403, new StatusBuilder().withCode(403).withReason("Forbidden").build()).always();

        assertEquals(Finalization.Outcome.FAULTED, salvageAbandoned(runId).outcome());
        assertEquals(before, units.objectsOf(runId).size());
    }
}
