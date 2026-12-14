package dev.codespire.runtime.k8s;

import dev.codespire.runtime.UnitNotStartedException;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.UnitRefusedException;
import io.fabric8.kubernetes.api.model.ConfigMap;
import io.fabric8.kubernetes.api.model.ConfigMapBuilder;
import io.fabric8.kubernetes.api.model.SecretBuilder;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClient;

import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The order in which {@code create} makes a unit, against the fabric8 mock API server. No kubelet runs here, so a
 * pod never starts: these tests cover what happens before and around the waits, not what a pod does.
 */
@EnableKubernetesMockClient(crud = true)
class CreateOrderTest {

    private static final String NAMESPACE = PodFixtures.CONFIG.namespace();

    private static final Duration SHORT_START = Duration.ofSeconds(2);

    KubernetesClient client;

    KubernetesMockServer server;

    private KubernetesRunRuntime runtime(Duration unitStartTimeout) {
        KubernetesRuntimeConfig base = PodFixtures.CONFIG;
        KubernetesRuntimeConfig config = new KubernetesRuntimeConfig(base.namespace(), base.publisherImage(),
                base.egressImage(), base.sealCanaries(), base.apiCanary(), base.dnsAddress(), base.dnsNamespace(),
                base.dnsLabels(), base.extraAllowedCidrs(), base.extraDeniedCidrs(), base.sealRounds(),
                base.sealTimeout(), base.sealDeadline(), unitStartTimeout, base.initTimeout(),
                base.agentRequestCpu(), base.agentRequestMemory(), base.nodeCanary());
        return new KubernetesRunRuntime(client, config, new RegistryImageReader(HttpClient.newHttpClient(), null));
    }

    private int objectCount() {
        return client.configMaps().inNamespace(NAMESPACE).list().getItems().size()
                + client.secrets().inNamespace(NAMESPACE).list().getItems().size()
                + client.network().v1().networkPolicies().inNamespace(NAMESPACE).list().getItems().size()
                + client.pods().inNamespace(NAMESPACE).list().getItems().size();
    }

    /** Keeps what a failed create would remove, so a test can read it. */
    private void refuseDeleteOf(String kind, String name) {
        server.expect().delete().withPath("/api/v1/namespaces/" + NAMESPACE + "/" + kind + "/" + name)
                .andReturn(403, new StatusBuilder().withCode(403).withReason("Forbidden").build()).always();
    }

    @Test
    void theAnchorExistsBeforeAnySecret() {
        // The crud mock answers every request itself, so the first Secret create is made to fail the way a real API
        // server would: a Secret of that name is already there, and the create meets 409.
        String runId = "TEST-run-anchor-first";
        String firstSecret = UnitNames.secretNames(runId).getFirst();
        client.secrets().inNamespace(NAMESPACE).resource(new SecretBuilder()
                .withNewMetadata().withName(firstSecret).withNamespace(NAMESPACE).endMetadata().build()).create();
        refuseDeleteOf("secrets", firstSecret);

        UnitNotStartedException failed = assertThrows(UnitNotStartedException.class,
                () -> runtime(SHORT_START).create(TestUnits.proxiedReview(runId)));

        assertTrue(failed.detail().contains("the API server answered 409"), failed.detail());
        assertNotNull(client.configMaps().inNamespace(NAMESPACE).withName(UnitNames.anchor(runId)).get(),
                "the anchor must exist before the first Secret is attempted, so a unit that fails there is found");
        assertEquals(0, client.network().v1().networkPolicies().inNamespace(NAMESPACE).list().getItems().size(),
                "create stops at the failed Secret");
    }

    /**
     * The detail is stored on the run row. fabric8's message carries the API server's URL, the request and the raw
     * Status ("secrets ... already exists"); only the code and the Status reason may reach the detail.
     */
    @Test
    void aRefusedObjectCreateNamesTheAnswerNotTheClientsMessage() {
        String runId = "TEST-run-refused-secret";
        String firstSecret = UnitNames.secretNames(runId).getFirst();
        client.secrets().inNamespace(NAMESPACE).resource(new SecretBuilder()
                .withNewMetadata().withName(firstSecret).withNamespace(NAMESPACE).endMetadata().build()).create();

        UnitNotStartedException failed = assertThrows(UnitNotStartedException.class,
                () -> runtime(SHORT_START).create(TestUnits.proxiedReview(runId)));

        assertTrue(failed.detail().startsWith("could not create the unit of run " + runId + ": the API server answered 409"),
                failed.detail());
        assertFalse(failed.detail().contains("http"), failed.detail());
        assertFalse(failed.detail().contains("already exists"), failed.detail());
        assertFalse(failed.detail().contains(firstSecret), failed.detail());
        assertNull(client.secrets().inNamespace(NAMESPACE).withName(UnitNames.secretNames(runId).get(1)).get(),
                "the cleanup still ran");
    }

    @Test
    void aRefusedAnchorCreateNamesTheAnswerAndCreatesNothing() {
        server.expect().post().withPath("/api/v1/namespaces/" + NAMESPACE + "/configmaps")
                .andReturn(403, new StatusBuilder().withCode(403).withReason("Forbidden")
                        .withMessage("TEST-raw-status-message").build())
                .once();

        UnitNotStartedException failed = assertThrows(UnitNotStartedException.class,
                () -> runtime(SHORT_START).create(TestUnits.proxiedReview("TEST-run-anchor-refused")));

        assertEquals("could not create the anchor of run TEST-run-anchor-refused: the API server answered 403 (Forbidden)",
                failed.detail());
        assertEquals(0, objectCount(), "a unit whose anchor was refused leaves no object behind");
    }

    @Test
    void aFailedCreateDeletesEverySecretAndTheAnchor() {
        // A Secret left behind by a unit that never started holds a credential nobody will use.
        String runId = "TEST-run-secrets-go";

        assertThrows(UnitNotStartedException.class, () -> runtime(SHORT_START).create(TestUnits.proxiedReview(runId)));

        for (String name : UnitNames.secretNames(runId)) {
            assertNull(client.secrets().inNamespace(NAMESPACE).withName(name).get(), name + " outlived the create");
        }
        assertNull(client.configMaps().inNamespace(NAMESPACE).withName(UnitNames.anchor(runId)).get(),
                "an anchor with nothing left to find is reported as a second result");
    }

    @Test
    void aRefusedUnitCreatesNothing() {
        UnitRefusedException refused = assertThrows(UnitRefusedException.class,
                () -> runtime(SHORT_START).create(TestUnits.withoutModelProxy("TEST-run-refused")));

        assertEquals("kubernetes_requires_credential_proxy", refused.detail());
        assertEquals(0, objectCount(), "a refused unit leaves no object behind");
    }

    @Test
    void aSecondCreateForTheSameRunIdFailsAndAdoptsNothing() {
        String runId = "TEST-run-twice";
        ConfigMap existing = new ConfigMapBuilder()
                .withNewMetadata().withName(UnitNames.anchor(runId)).withNamespace(NAMESPACE)
                .withLabels(UnitNames.labels(runId, KubernetesRunRuntime.ANCHOR_ROLE)).endMetadata()
                .build();
        client.configMaps().inNamespace(NAMESPACE).resource(existing).create();

        RuntimeCallFailedException twice = assertThrows(RuntimeCallFailedException.class,
                () -> runtime(SHORT_START).create(TestUnits.proxiedReview(runId)));

        assertTrue(twice.getMessage().contains("already exists"), twice.getMessage());
        // fabric8's 409 names the API server's URL, the request and the raw Status ("configmaps ... already
        // exists"): none of it may leave the arm, as a cause, a suppressed exception or text.
        assertNull(twice.getCause(), "fabric8's exception is not attached");
        assertEquals(0, twice.getSuppressed().length);
        assertFalse(twice.getMessage().contains("http"), twice.getMessage());
        assertFalse(twice.getMessage().contains("configmaps"), twice.getMessage());
        assertEquals(1, objectCount(), "only the anchor that was there before; nothing was added to it");
    }

    @Test
    void aProxyPodThatNeverStartsFailsWithinTheStartTimeoutAndAnUndeletedAnchorNamesTheRun() {
        String runId = "TEST-run-never-starts";
        refuseDeleteOf("configmaps", UnitNames.anchor(runId));
        long started = System.nanoTime();

        UnitNotStartedException notStarted = assertThrows(UnitNotStartedException.class,
                () -> runtime(SHORT_START).create(TestUnits.proxiedReview(runId)));

        Duration took = Duration.ofNanos(System.nanoTime() - started);
        assertTrue(took.compareTo(SHORT_START.plusSeconds(10)) < 0, "the wait was not bounded: " + took);
        assertTrue(notStarted.detail().contains("did not start within " + SHORT_START), notStarted.detail());
        List<ConfigMap> anchors = client.configMaps().inNamespace(NAMESPACE)
                .withLabel(UnitNames.UNIT_LABEL, UnitNames.digest(runId)).list().getItems();
        assertEquals(1, anchors.size(), "the anchor is still listed by the unit label");
        assertEquals(runId, anchors.getFirst().getMetadata().getAnnotations().get(UnitNames.RUN_ID_ANNOTATION));
        assertEquals(String.valueOf(TestUnits.proxiedReview(runId).wallClock().toSeconds()),
                anchors.getFirst().getMetadata().getAnnotations().get(KubernetesRunRuntime.WALL_CLOCK_ANNOTATION));
        assertEquals(null, client.pods().inNamespace(NAMESPACE).withName(UnitNames.unitPod(runId)).get(),
                "no unit pod before the proxies start");
    }
}
