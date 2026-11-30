package dev.codespire.runworker;

import dev.codespire.runtime.k8s.ClusterSelfCheck;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The self-check's settings: refused at startup naming the variable, never handed to the probes half-formed. */
class KubernetesSelfCheckSettingsTest {

    static final String CHART_LABELS = "app.kubernetes.io/name=spire,app.kubernetes.io/component=run-worker";

    private static final int CANARY_PORT = 34_084;

    static KubernetesSelfCheckSettings settings() {
        KubernetesSelfCheckSettings settings = new KubernetesSelfCheckSettings();
        settings.mode = "enforce";
        settings.workerLabels = CHART_LABELS;
        settings.ownNamespace = Optional.of("TEST-app");
        settings.podIp = Optional.of("10.0.0.7");
        return settings;
    }

    private static String refusal(KubernetesSelfCheckSettings settings) {
        return assertThrows(IllegalStateException.class, () -> settings.worker(CANARY_PORT)).getMessage();
    }

    @Test
    void theWorkerIsItsPodIpOnTheCanaryPortItsNamespaceAndTheChartsLabels() {
        ClusterSelfCheck.Worker worker = settings().worker(CANARY_PORT);

        assertEquals(new ClusterSelfCheck.Worker("10.0.0.7:34084", "TEST-app", Map.of(
                "app.kubernetes.io/name", "spire", "app.kubernetes.io/component", "run-worker")), worker);
    }

    @Test
    void theModeIsEnforceOrSkipInAnyCase() {
        KubernetesSelfCheckSettings skip = settings();
        skip.mode = " SKIP ";

        assertEquals(KubernetesSelfCheckSettings.Mode.ENFORCE, settings().mode());
        assertEquals(KubernetesSelfCheckSettings.Mode.SKIP, skip.mode());
    }

    @Test
    void anUnknownModeIsRefusedNamingItsVariable() {
        KubernetesSelfCheckSettings settings = settings();
        settings.mode = "TEST-mode";

        String message = assertThrows(IllegalStateException.class, settings::mode).getMessage();

        assertTrue(message.startsWith("SPIRE_RUN_K8S_SELF_CHECK is TEST-mode"), message);
    }

    /** An empty selector would let the probes reach every pod of the worker's namespace. */
    @Test
    void noWorkerLabelsAreRefused() {
        KubernetesSelfCheckSettings settings = settings();
        settings.workerLabels = " , ";

        assertTrue(refusal(settings).startsWith("SPIRE_RUN_K8S_SELF_CHECK_WORKER_LABELS is empty"));
    }

    @Test
    void aLabelThatIsNotKeyEqualsValueIsRefusedNamingItsVariable() {
        KubernetesSelfCheckSettings settings = settings();
        settings.workerLabels = "app.kubernetes.io/name";

        assertTrue(refusal(settings).startsWith("SPIRE_RUN_K8S_SELF_CHECK_WORKER_LABELS holds"));
    }

    @Test
    void aPodIpThatIsNotAnAddressIsRefusedNamingItsVariable() {
        KubernetesSelfCheckSettings settings = settings();
        settings.podIp = Optional.of("TEST-host");

        assertTrue(refusal(settings).startsWith("SPIRE_RUN_POD_IP is TEST-host"));
    }

    @Test
    void aMissingPodIpOrNamespaceIsRefusedNamingItsVariable() {
        KubernetesSelfCheckSettings noIp = settings();
        noIp.podIp = Optional.empty();
        KubernetesSelfCheckSettings noNamespace = settings();
        noNamespace.ownNamespace = Optional.of(" ");

        assertTrue(refusal(noIp).startsWith("SPIRE_RUN_POD_IP is not set"));
        assertTrue(refusal(noNamespace).startsWith("SPIRE_RUN_POD_NAMESPACE is not set"));
        assertTrue(refusal(noIp).endsWith("sets SPIRE_RUN_K8S_SELF_CHECK=skip instead."), refusal(noIp));
    }
}
