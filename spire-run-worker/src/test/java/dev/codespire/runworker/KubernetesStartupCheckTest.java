package dev.codespire.runworker;

import dev.codespire.runtime.k8s.ClusterNotFitException;
import dev.codespire.runtime.k8s.ClusterSelfCheck;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/** The run worker refuses to start on a cluster the self-check refuses, and runs nothing new on Docker (M5-FR-38). */
class KubernetesStartupCheckTest {

    private static final int CONNECT_TIMEOUT_MS = 5_000;

    private final SealCanaryListener listener = new SealCanaryListener();

    @AfterEach
    void stop() {
        listener.stop();
    }

    /** A check on the Kubernetes arm whose canary listens on a free port. */
    private KubernetesStartupCheck check() {
        listener.runtimeName = Optional.of("kubernetes");
        listener.port = 0;
        listener.start(null);
        KubernetesStartupCheck check = new KubernetesStartupCheck();
        check.runtimeName = Optional.of("kubernetes");
        check.settings = KubernetesSelfCheckSettingsTest.settings();
        check.canary = listener;
        return check;
    }

    /** Settings, canary and runtimes are all unset: touching any of them on Docker would throw. */
    @Test
    void onDockerNothingIsChecked() {
        KubernetesStartupCheck check = new KubernetesStartupCheck();
        check.runtimeName = Optional.of("docker");

        assertDoesNotThrow(() -> check.check(null));
    }

    /** The arm refuses an unproxied unit, so a worker that takes drafts and does not proxy them says so at its start. */
    @Test
    void aWorkerThatTakesDraftsAndDoesNotProxyThemIsWarnedAbout() {
        assertTrue(drafts("on", CredentialProxyMode.REVIEWS).refusesDrafts());
        assertFalse(drafts("on", CredentialProxyMode.ALL).refusesDrafts());
        assertFalse(drafts("off", CredentialProxyMode.REVIEWS).refusesDrafts());
    }

    private static KubernetesStartupCheck drafts(String buildLane, CredentialProxyMode mode) {
        KubernetesStartupCheck check = new KubernetesStartupCheck();
        check.buildLane = BuildLaneTest.lane(buildLane);
        check.credentialProxyMode = mode;
        return check;
    }

    @Test
    void onKubernetesTheWorkerIsItsPodIpCanaryPortNamespaceAndLabels() {
        KubernetesStartupCheck check = check();
        List<ClusterSelfCheck.Worker> checked = new ArrayList<>();

        check.verify(checked::add);

        assertEquals(List.of(new ClusterSelfCheck.Worker("10.0.0.7:" + listener.listeningPort(), "TEST-app",
                Map.of("app.kubernetes.io/name", "spire", "app.kubernetes.io/component", "run-worker"))), checked);
    }

    @Test
    void aClusterThatIsNotFitRefusesStartupNamingTheReason() {
        KubernetesStartupCheck check = check();

        String message = assertThrows(IllegalStateException.class, () -> check.verify(worker -> {
            throw new ClusterNotFitException(ClusterNotFitException.EGRESS_NOT_ENFORCED, "TEST-detail");
        })).getMessage();

        assertTrue(message.contains("egress_not_enforced"), message);
        assertTrue(message.contains("TEST-detail"), message);
        assertTrue(message.contains("NetworkPolicy"), message);
    }

    @Test
    void skipRunsNoCheckAndLogsAWarning() {
        KubernetesStartupCheck check = check();
        check.settings.mode = "skip";

        assertDoesNotThrow(() -> check.verify(worker -> fail("skip must run no self-check")));
    }

    @Test
    void anUnknownModeRefusesStartupNamingTheVariable() {
        KubernetesStartupCheck check = check();
        check.settings.mode = "TEST-mode";

        String message = assertThrows(IllegalStateException.class,
                () -> check.verify(worker -> fail("an unknown mode must run no self-check"))).getMessage();

        assertTrue(message.contains("SPIRE_RUN_K8S_SELF_CHECK"), message);
    }

    /** The self-check's peer probe needs the canary: it accepts a connect before verify is called. */
    @Test
    void theCheckRunsOnlyAfterTheCanaryListens() {
        KubernetesStartupCheck check = check();
        List<Integer> reached = new ArrayList<>();

        check.verify(worker -> reached.add(connect(listener.listeningPort())));

        assertEquals(List.of(listener.listeningPort()), reached);
    }

    @Test
    void aCanaryThatDoesNotListenRefusesStartup() {
        KubernetesStartupCheck check = new KubernetesStartupCheck();
        check.settings = KubernetesSelfCheckSettingsTest.settings();
        check.canary = new SealCanaryListener();

        String message = assertThrows(IllegalStateException.class,
                () -> check.verify(worker -> fail("no canary, no self-check"))).getMessage();

        assertTrue(message.contains("canary is not listening"), message);
    }

    /** CDI notifies a lower priority first; the messaging channels start at LIBRARY_BEFORE. */
    @Test
    void theCanaryListensFirstAndTheCheckRunsBeforeAnyRunIsTaken() throws NoSuchMethodException {
        assertTrue(SealCanaryListener.PRIORITY < KubernetesStartupCheck.PRIORITY);
        assertTrue(KubernetesStartupCheck.PRIORITY < jakarta.interceptor.Interceptor.Priority.LIBRARY_BEFORE);
        assertEquals(SealCanaryListener.PRIORITY, observerPriority(SealCanaryListener.class, "start"));
        assertEquals(KubernetesStartupCheck.PRIORITY, observerPriority(KubernetesStartupCheck.class, "check"));
    }

    private static int observerPriority(Class<?> type, String method) throws NoSuchMethodException {
        jakarta.annotation.Priority priority = type.getDeclaredMethod(method, io.quarkus.runtime.StartupEvent.class)
                .getParameters()[0].getAnnotation(jakarta.annotation.Priority.class);
        assertTrue(priority != null, type.getSimpleName() + "." + method + " has no @Priority");
        return priority.value();
    }

    private static int connect(int port) {
        try (Socket probe = new Socket()) {
            probe.connect(new InetSocketAddress("127.0.0.1", port), CONNECT_TIMEOUT_MS);
            return port;
        } catch (IOException e) {
            throw new UncheckedIOException("the canary did not accept", e);
        }
    }
}
