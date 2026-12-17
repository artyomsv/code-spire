package dev.codespire.runtime.k8s;

import dev.codespire.runtime.EgressAttempt;
import dev.codespire.runtime.EgressPolicy;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.server.mock.EnableKubernetesMockClient;
import io.fabric8.kubernetes.client.server.mock.KubernetesMockServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static dev.codespire.runtime.k8s.MockUnits.NAMESPACE;
import static dev.codespire.runtime.k8s.MockUnits.ended;
import static dev.codespire.runtime.k8s.MockUnits.started;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The web pod through a unit's life, against the mock API server: made before the unit pod, gone with the unit. */
@EnableKubernetesMockClient(crud = true)
class WebPodLifecycleTest {

    KubernetesClient client;

    KubernetesMockServer server;

    private MockUnits units;

    @BeforeEach
    void units() {
        units = new MockUnits(client);
    }

    private static RunUnitSpec spec(String runId) {
        return TestUnits.pushing(runId).withWeb(new EgressPolicy(EgressPolicy.Mode.REPORT, Set.of()));
    }

    private void markWebStarted(String runId) {
        units.setStatus(UnitNames.webPod(runId), new MockUnits.Status("Running", null,
                List.of(ended(PodSupport.SEAL, 0)), List.of(started(WebPod.WEB_PROXY))));
    }

    private Object secret(String runId) {
        return client.secrets().inNamespace(NAMESPACE).withName(UnitNames.environmentSecret(runId, "web")).get();
    }

    @Test
    void theUnitPodWaitsForTheWebProxyAndKnowsItsAddress() {
        String runId = "TEST-run-web";
        CompletableFuture<Object> creating = CompletableFuture.supplyAsync(() -> units.runtime().create(spec(runId)));
        units.markProxiesStarted(runId);
        markWebStarted(runId);
        units.awaitPod(UnitNames.unitPod(runId));

        Pod unitPod = client.pods().inNamespace(NAMESPACE).withName(UnitNames.unitPod(runId)).get();
        assertEquals(List.of("spire-web"), unitPod.getSpec().getHostAliases().getLast().getHostnames());
        assertThrows(Exception.class, creating::join, "nothing marks the agent as started here");
    }

    /** The agent never starts without the way out it was promised, and nothing of the unit stays. */
    @Test
    void aWebProxyThatNeverStartsFailsTheRunAndLeavesNothing() {
        String runId = "TEST-run-web-never";
        CompletableFuture<Object> creating = CompletableFuture.supplyAsync(() -> units.runtime().create(spec(runId)));
        units.markProxiesStarted(runId);

        Throwable failed = assertThrows(Exception.class, creating::join).getCause();

        assertTrue(failed instanceof UnitNotStartedException, String.valueOf(failed));
        assertTrue(((UnitNotStartedException) failed).detail().contains(UnitNames.webPod(runId)), failed.toString());
        assertEquals(List.of(), units.podsOf(runId));
        assertNull(secret(runId));
        assertNull(units.anchorOf(runId));
    }

    @Test
    void cancelStopsTheWebPodToo() {
        String runId = "TEST-run-web-cancel";
        units.seedAnchor(runId);
        UnitContext unit = new UnitContext(spec(runId), PodFixtures.CONFIG, MockUnits.owner(runId));
        client.pods().inNamespace(NAMESPACE).resource(WebPod.of(unit)).create();
        UnitSecrets.of(unit.spec(), unit.config(), unit.anchor())
                .forEach(secret -> client.secrets().inNamespace(NAMESPACE).resource(secret).create());

        units.runtime().cancel(MockUnits.handle(runId));

        assertEquals(List.of(), units.podsOf(runId));
        assertNull(secret(runId));
    }

    private void logOf(String pod, String container, String body) {
        server.expect().get().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + pod + "/log?pretty=false&container="
                + container + "&limitBytes=" + ProxyRecords.MAX_LOG_CHARS).andReturn(200, body).always();
    }

    /** A fault on the web log keeps the model's record, which is what names a run's blocked host. */
    @Test
    void aWebLogThatCannotBeReadKeepsTheModelsRecord() {
        String runId = "TEST-run-web-unread";
        logOf(UnitNames.proxyPod(runId), ProxyPod.EGRESS_PROXY, "CONNECT   Dec 17 20:38:16.701 [1]: Request (file descriptor 5): "
                + "CONNECT api.test-vendor.example:443 HTTP/1.1\n");
        server.expect().get().withPath("/api/v1/namespaces/" + NAMESPACE + "/pods/" + UnitNames.webPod(runId)
                + "/log?pretty=false&container=" + WebPod.WEB_PROXY + "&limitBytes=" + ProxyRecords.MAX_LOG_CHARS)
                .andReturn(500, "TEST-fault").always();

        assertEquals(List.of("api.test-vendor.example"),
                new ProxyRecords(client, NAMESPACE).egress(runId).stream().map(EgressAttempt::host).toList());
    }

    /** One host may be opened on the model's way and refused on the agent's: both are kept, each with its source. */
    @Test
    void theRecordSaysWhichProxySawAHost() {
        String runId = "TEST-run-web-record", asked = "CONNECT   Dec 17 20:38:16.701 [1]: Request (file descriptor 5): "
                + "CONNECT api.test-vendor.example:443 HTTP/1.1\n";
        logOf(UnitNames.proxyPod(runId), ProxyPod.EGRESS_PROXY, asked + "CONNECT   Dec 17 20:38:16.711 [1]: "
                + "Established connection to host \"api.test-vendor.example\" using file descriptor 6.\n");
        logOf(UnitNames.webPod(runId), WebPod.WEB_PROXY, asked + "NOTICE    Dec 17 20:38:16.730 [1]: "
                + "Proxying refused on filtered domain \"api.test-vendor.example\"\n");

        EgressAttempt refused = new EgressAttempt("api.test-vendor.example", 443, false);
        assertEquals(List.of(new EgressAttempt("api.test-vendor.example", 443, true), refused.from(EgressAttempt.Source.WEB)),
                new ProxyRecords(client, NAMESPACE).egress(runId));
    }
}
