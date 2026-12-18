package dev.codespire.runtime.k8s;

import dev.codespire.runtime.ContainerSpec;
import dev.codespire.runtime.EgressAttempt;
import dev.codespire.runtime.ModelProxyReport;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.Pod;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code egressOf} and {@code modelProxyOf} on the kind cluster: the real egress proxy's log, the kubelet's probes
 * included, and a model proxy stand-in ({@code spire-test-model-stub:TEST}) that prints two lines in the model
 * proxy's format and asks the egress proxy beside it for one allowed host and one that is not allowed.
 */
@Tag("kind")
class ProxyRecordsIT {

    private static final String MODEL_STUB_IMAGE = "spire-test-model-stub:TEST";

    /** In the unit's egress allowlist ({@link ClusterUnits}). */
    private static final String ALLOWED_HOST = "api.test-vendor.example";

    private static final String DENIED_HOST = "test-denied.example";

    private static final Duration RECORDS_WITHIN = Duration.ofSeconds(120);

    private static final Duration POD_GONE_WITHIN = Duration.ofSeconds(30);

    private static String namespace;

    private static KubernetesRunRuntime runtime;

    private static RunHandle unit;

    @BeforeAll
    static void startAUnitAndWaitForBothRecords() throws InterruptedException {
        namespace = KindCluster.newNamespace("test-records");
        runtime = ClusterUnits.runtime(ClusterUnits.config(namespace));
        unit = runtime.create(stubbedUnit(ClusterUnits.runId()));
        // Waited for on the raw logs, not through the arm: a broken read must fail its own test, not all of them.
        String proxyPod = UnitNames.proxyPod(unit.runId());
        awaitTrue(() -> rawLog(proxyPod, ProxyPod.EGRESS_PROXY).contains("\"" + DENIED_HOST + "\"")
                && rawLog(proxyPod, ProxyPod.MODEL_PROXY).contains("-> refused"), RECORDS_WITHIN,
                "the stub's last egress request and both model lines");
    }

    private static String rawLog(String pod, String container) {
        return KindCluster.client().pods().inNamespace(namespace).withName(pod).inContainer(container).getLog();
    }

    @AfterAll
    static void removeTheUnit() {
        try {
            if (unit != null) {
                runtime.destroy(unit);
            }
        } finally {
            ClusterUnits.deleteNamespace(namespace);
        }
    }

    private static RunUnitSpec stubbedUnit(String runId) {
        return ClusterUnits.unit(runId, "sleep 600").withModelProxy(
                new ContainerSpec(MODEL_STUB_IMAGE, List.of(), Map.of("TEST_MODEL", "TEST-value"), List.of()));
    }

    @Test
    void theModelProxysLinesBecomeTheReport() {
        ModelProxyReport report = runtime.modelProxyOf(unit);

        assertEquals(2, report.requests());
        assertEquals(Map.of("/TEST/model", 1), report.unauthorized());
        assertEquals(List.of("<refused>"), report.refusedPaths());
    }

    @Test
    void theEgressProxysRealLinesBecomeAttempts() {
        // The allowed host is a reserved name that resolves nowhere, so the proxy let it through and reached nothing.
        assertEquals(List.of(new EgressAttempt(ALLOWED_HOST, 443, true, true, EgressAttempt.Source.MODEL),
                        new EgressAttempt(DENIED_HOST, 443, false)),
                runtime.egressOf(unit));
    }

    /** Seen live in slice 1: tinyproxy refuses the kubelet's TCP startup probe on every unit, and logs it. */
    @Test
    void theKubeletsRefusedStartupProbeIsNotAnAttempt() {
        Pod proxyPod = ClusterUnits.pod(namespace, UnitNames.proxyPod(unit.runId()));
        assertNotNull(proxyPod, "the proxy pod");
        String nodeAddress = proxyPod.getStatus().getHostIP();

        for (EgressAttempt attempt : runtime.egressOf(unit)) {
            assertFalse(attempt.host().equals(nodeAddress), "the node's probe became an attempt: " + attempt);
        }
    }

    @Test
    void afterCancelThereIsNoRecordAndNoError() throws InterruptedException {
        RunHandle cancelled = runtime.create(stubbedUnit(ClusterUnits.runId()));
        try {
            runtime.cancel(cancelled);
            String proxyPod = UnitNames.proxyPod(cancelled.runId());
            awaitTrue(() -> ClusterUnits.pod(namespace, proxyPod) == null, POD_GONE_WITHIN,
                    "the cancelled unit's proxy pod to go");

            assertEquals(List.of(), runtime.egressOf(cancelled));
            assertEquals(ModelProxyReport.NONE, runtime.modelProxyOf(cancelled));
        } finally {
            runtime.destroy(cancelled);
        }
    }

    private static void awaitTrue(BooleanSupplier condition, Duration within, String what)
            throws InterruptedException {
        long deadline = System.nanoTime() + within.toNanos();
        while (!condition.getAsBoolean()) {
            assertTrue(System.nanoTime() < deadline, "waited " + within + " for " + what);
            TimeUnit.SECONDS.sleep(1);
        }
    }
}
