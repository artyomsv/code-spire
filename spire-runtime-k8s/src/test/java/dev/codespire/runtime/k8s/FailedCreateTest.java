package dev.codespire.runtime.k8s;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.Status;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What a create that failed leaves behind (M5-AC-14). No proxy ever starts here, so every create times out. */
@EnableKubernetesMockClient(crud = true)
class FailedCreateTest {

    KubernetesClient client;

    KubernetesMockServer server;

    private MockUnits units;

    @BeforeEach
    void units() {
        units = new MockUnits(client);
    }

    private void refuseDeleteOf(String kind, String name) {
        Status forbidden = new StatusBuilder().withCode(403).withReason("Forbidden").build();
        server.expect().delete().withPath("/api/v1/namespaces/" + NAMESPACE + "/" + kind + "/" + name)
                .andReturn(403, forbidden).always();
    }

    private UnitNotStartedException failedCreate(String runId) {
        return assertInstanceOf(UnitNotStartedException.class,
                MockUnits.failureOf(units.createInBackground(runId)));
    }

    private static void assertIsTheStartsOwnFailure(UnitNotStartedException failed) {
        assertTrue(failed.detail().contains("did not start within"), failed.detail());
    }

    @Test
    void aFailedCreateLeavesNoObjectOfTheUnit() {
        String runId = "TEST-run-fails-clean";

        UnitNotStartedException failed = failedCreate(runId);

        assertIsTheStartsOwnFailure(failed);
        assertEquals(List.of(), units.objectsOf(runId));
    }

    @Test
    void aRefusedDeleteKeepsTheAnchorSoTheUnitCanBeFound() {
        String runId = "TEST-run-delete-refused";
        refuseDeleteOf("pods", UnitNames.proxyPod(runId));

        UnitNotStartedException failed = failedCreate(runId);

        assertIsTheStartsOwnFailure(failed);
        assertNotNull(units.anchorOf(runId), "a pod that is still there has no anchor to find it by");
        assertEquals(List.of(), units.secretsOf(runId), "one refused delete kept a credential");
        assertTrue(failed.getSuppressed()[0].getMessage().contains(UnitNames.proxyPod(runId)
                + ": the API server answered 403 (Forbidden)"), failed.getSuppressed()[0].getMessage());
    }

    /** The clone's token is the write token of a unit that pushes, and its agent must not run beside it. */
    @Test
    void aUnitThatPushesDoesNotRunWhileItsCloneCredentialStays() {
        String runId = "TEST-run-fetch-secret-kept";
        String fetch = UnitNames.environmentSecret(runId, "fetch");
        refuseDeleteOf("secrets", fetch);

        UnitTeardown teardown = new UnitTeardown(client, NAMESPACE);

        assertThrows(UnitNotStartedException.class, () -> teardown.dropFetchSecret(TestUnits.pushing(runId)));
        assertDoesNotThrow(() -> teardown.dropFetchSecret(TestUnits.withoutInputs(runId)), "a reader's token may wait");
    }

    @Test
    void theCreatesOwnFailureIsTheOneThrown() {
        String runId = "TEST-run-anchor-refused";
        refuseDeleteOf("configmaps", UnitNames.anchor(runId));

        UnitNotStartedException failed = failedCreate(runId);

        assertIsTheStartsOwnFailure(failed);
        assertEquals(1, failed.getSuppressed().length);
        assertTrue(failed.getSuppressed()[0].getMessage().contains("the rest of the unit"),
                failed.getSuppressed()[0].getMessage());
    }
}
