package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.PodBuilder;
import io.fabric8.kubernetes.api.model.PodConditionBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CompletableFuture;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static dev.codespire.runtime.k8s.MockUnits.failureOf;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A unit pod that cannot be placed on its proxy pod's node (the required pod affinity) stays Pending and
 * Unschedulable. The bounded start wait ends it as a unit that did not start, naming the scheduler's reason, against
 * the fabric8 mock API server ({@link MockUnits}).
 */
@EnableKubernetesMockClient(crud = true)
class UnitPlacementTest {

    private static final String SCHEDULER_MESSAGE =
            "0/3 nodes are available: 1 Insufficient memory, 2 node(s) didn't match pod affinity rules.";

    KubernetesClient client;

    private MockUnits units;

    @BeforeEach
    void units() {
        units = new MockUnits(client);
    }

    private void markUnschedulable(String name) {
        units.awaitPod(name);
        client.pods().inNamespace(NAMESPACE).withName(name).editStatus(pod -> new PodBuilder(pod)
                .withNewStatus()
                .withPhase("Pending")
                .withConditions(new PodConditionBuilder().withType("PodScheduled").withStatus("False")
                        .withReason("Unschedulable").withMessage(SCHEDULER_MESSAGE).build())
                .endStatus()
                .build());
    }

    @Test
    void aUnitPodThatCannotJoinItsProxyPodsNodeFailsNamingTheSchedulersReason() {
        String runId = "TEST-run-unschedulable";
        CompletableFuture<RunHandle> creating = units.createInBackground(runId);
        units.markProxiesStarted(runId);
        markUnschedulable(UnitNames.unitPod(runId));

        UnitNotStartedException failed = assertInstanceOf(UnitNotStartedException.class, failureOf(creating));

        assertTrue(failed.detail().contains("not scheduled: Unschedulable " + SCHEDULER_MESSAGE), failed.detail());
        assertFalse(failed.imageProblem(), "a node with no room is the runtime's fault, not the image's");
        assertEquals(List.of(), units.podsOf(runId), "a pod of the failed create was left");
    }
}
