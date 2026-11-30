package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RunHandle;
import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.HasMetadata;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static dev.codespire.runtime.k8s.MockUnits.ended;
import static dev.codespire.runtime.k8s.MockUnits.failureOf;
import static dev.codespire.runtime.k8s.MockUnits.handle;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * {@code discoverUnits}, {@code destroy} and create's own cleanup against the fabric8 mock API server
 * ({@link MockUnits}). Cancel is {@link CancelTest}, salvage {@link SalvageTest}.
 */
@EnableKubernetesMockClient(crud = true)
class LifecycleTest {

    KubernetesClient client;

    private MockUnits units;

    @BeforeEach
    void units() {
        units = new MockUnits(client);
    }

    // ---- discover and destroy ----

    @Test
    void aUnitLeftHalfMadeIsDiscoveredAndDestroyed() {
        String runId = "TEST-run-half-made";
        units.seedAnchor(runId);
        units.seedSecrets(runId);
        KubernetesRunRuntime runtime = units.runtime();

        assertEquals(List.of(handle(runId)), runtime.discoverUnits());

        runtime.destroy(handle(runId));

        assertEquals(List.of(), runtime.discoverUnits());
        assertEquals(List.of(), units.objectsOf(runId), "nothing of the unit is left");
    }

    @Test
    void destroyDeletesEverySecretByName() {
        // Unlabelled, so only a delete by name can find them: the arm may not list Secrets.
        String runId = "TEST-run-secrets-by-name";
        units.seedAnchor(runId);
        for (String name : UnitNames.secretNames(runId)) {
            client.secrets().inNamespace(NAMESPACE).resource(new SecretBuilder()
                    .withNewMetadata().withName(name).withNamespace(NAMESPACE).endMetadata().build()).create();
        }
        KubernetesRunRuntime runtime = units.runtime();

        runtime.destroy(handle(runId));

        assertEquals(List.of(), units.secretsOf(runId), "every one of the seven names was deleted");
        assertDoesNotThrow(() -> runtime.destroy(handle(runId)), "a 404 on each name is not an error");
    }

    @Test
    void destroyTouchesNothingOfAnotherUnit() {
        String destroyed = "TEST-run-destroyed";
        String kept = "TEST-run-kept";
        units.seedUnit(destroyed);
        units.seedUnit(kept);
        int keptBefore = units.objectsOf(kept).size();

        units.runtime().destroy(handle(destroyed));

        assertEquals(List.of(), units.objectsOf(destroyed));
        assertEquals(keptBefore, units.objectsOf(kept).size(), "destroy reached another unit's objects");
        assertEquals(List.of(handle(kept)), units.runtime().discoverUnits());
    }

    @Test
    void anAnchorWhoseNameIsNotItsRunIdsIsNotDiscovered() {
        String runId = "TEST-run-real";
        units.seedAnchor(runId);
        client.configMaps().inNamespace(NAMESPACE).resource(new ConfigMapBuilder()
                .withNewMetadata().withName("unit-0000000000000000").withNamespace(NAMESPACE)
                .withLabels(UnitNames.labels("TEST-run-foreign", KubernetesRunRuntime.ANCHOR_ROLE))
                .withAnnotations(Map.of(UnitNames.RUN_ID_ANNOTATION, "TEST-run-foreign"))
                .endMetadata().build()).create();

        assertEquals(List.of(handle(runId)), units.runtime().discoverUnits());
    }

    // ---- create's own cleanup ----

    @Test
    void theFetchSecretIsDeletedOnceFetchHasEnded() throws Exception {
        String runId = "TEST-run-fetch-secret";
        CompletableFuture<RunHandle> creating = units.createInBackground(runId);
        units.markProxiesStarted(runId);
        units.markAgentRunning(runId);

        assertEquals(handle(runId), creating.get(30, TimeUnit.SECONDS));

        String fetch = UnitNames.environmentSecret(runId, "fetch");
        assertNull(client.secrets().inNamespace(NAMESPACE).withName(fetch).get(), "the forge credential stayed");
        assertEquals(UnitNames.secretNames(runId).size() - 1, units.secretsOf(runId).size(),
                "only the fetch Secret goes");
    }

    @Test
    void aFetchThatFailsStopsBothPods() {
        String runId = "TEST-run-fetch-fails";
        CompletableFuture<RunHandle> creating = units.createInBackground(runId);
        units.markProxiesStarted(runId);
        units.setStatus(UnitNames.unitPod(runId), new MockUnits.Status("Failed", null,
                List.of(ended(UnitPod.SEAL, 0), ended(UnitPod.FETCH, 1)), List.of()));

        assertInstanceOf(IllegalStateException.class, failureOf(creating));

        assertEquals(List.of(), units.podsOf(runId), "a pod of a failed create was left running");
        assertNotNull(units.anchorOf(runId), "the anchor stays for destroy");
    }

    @Test
    void everyUnitObjectBlocksItsAnchorsDeletion() throws Exception {
        // A started unit: a failed create deletes its pods and Secrets, which would leave little to inspect.
        String runId = "TEST-run-owner";
        CompletableFuture<RunHandle> creating = units.createInBackground(runId);
        units.markProxiesStarted(runId);
        units.markAgentRunning(runId);
        assertEquals(handle(runId), creating.get(30, TimeUnit.SECONDS));

        List<HasMetadata> owned = new ArrayList<>(units.secretsOf(runId));
        owned.addAll(client.network().v1().networkPolicies().inNamespace(NAMESPACE)
                .withLabel(UnitNames.UNIT_LABEL, UnitNames.digest(runId)).list().getItems());
        owned.addAll(units.podsOf(runId));
        // Every Secret but the fetch one, which create drops once the agent runs; two policies; two pods.
        assertEquals(UnitNames.secretNames(runId).size() - 1 + 2 + 2, owned.size());
        for (HasMetadata object : owned) {
            OwnerReference reference = object.getMetadata().getOwnerReferences().getFirst();
            assertEquals(Boolean.TRUE, reference.getBlockOwnerDeletion(), object.getMetadata().getName());
            assertEquals(Boolean.TRUE, reference.getController(), object.getMetadata().getName());
        }
    }

    @Test
    void anInterruptedCreateStillDeletesEveryPodAndSecret() throws Exception {
        // fabric8's blocking calls fail at once on an interrupted thread: the cleanup must not run with the flag set.
        String runId = "TEST-run-interrupted";
        // The fixture's 60 s start timeout: the interrupt, not a short wait running out, must be what ends create.
        KubernetesRunRuntime runtime = new KubernetesRunRuntime(client, PodFixtures.CONFIG,
                new RegistryImageReader(HttpClient.newHttpClient(), null));
        List<RuntimeException> thrown = new ArrayList<>();
        List<Boolean> interruptedAfter = new ArrayList<>();
        Thread creator = Thread.ofPlatform().start(() -> {
            try {
                runtime.create(TestUnits.proxiedReview(runId));
            } catch (RuntimeException e) {
                thrown.add(e);
            }
            interruptedAfter.add(Thread.currentThread().isInterrupted());
        });
        units.awaitPod(UnitNames.proxyPod(runId));

        creator.interrupt();

        assertEquals(true, creator.join(Duration.ofSeconds(30)), "create never returned");
        assertEquals(1, thrown.size(), "create returned a handle although it was interrupted");
        assertEquals(List.of(), units.podsOf(runId), "a pod of an interrupted create was left");
        assertEquals(List.of(), units.secretsOf(runId), "a Secret of an interrupted create was left");
        assertEquals(List.of(true), interruptedAfter, "the interrupt was not handed back to the caller");
    }
}
