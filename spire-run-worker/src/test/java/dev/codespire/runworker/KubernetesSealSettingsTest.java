package dev.codespire.runworker;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static dev.codespire.runworker.KubernetesRuntimeSettingsTest.config;
import static dev.codespire.runworker.KubernetesRuntimeSettingsTest.refusal;
import static dev.codespire.runworker.KubernetesRuntimeSettingsTest.settings;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The seal's settings are refused at startup, naming the variable, rather than by each unit's {@code spire-seal}. */
class KubernetesSealSettingsTest {

    private static void assertRefusedNaming(KubernetesRuntimeSettings settings, String variable) {
        String message = refusal(settings);
        assertTrue(message.startsWith(variable + " is "), message);
    }

    @Test
    void theDefaultsAreAccepted() {
        assertDoesNotThrow(() -> config(settings()));
    }

    @Test
    void noRoundsIsRefused() {
        KubernetesRuntimeSettings settings = settings();
        settings.sealRounds = 0;

        assertRefusedNaming(settings, "SPIRE_RUN_K8S_SEAL_ROUNDS");
    }

    @Test
    void aTimeoutUnderAMillisecondOrNotInWholeMillisecondsIsRefused() {
        KubernetesRuntimeSettings zero = settings();
        zero.sealTimeout = Duration.ZERO;
        KubernetesRuntimeSettings cut = settings();
        cut.sealTimeout = Duration.ofNanos(1_500_000);

        assertRefusedNaming(zero, "SPIRE_RUN_K8S_SEAL_TIMEOUT");
        assertRefusedNaming(cut, "SPIRE_RUN_K8S_SEAL_TIMEOUT");
    }

    @Test
    void aDeadlineUnderASecondOrNotInWholeSecondsIsRefused() {
        // 500ms would reach the pod as --deadline-s 0, and 1500ms as 1.
        KubernetesRuntimeSettings tooShort = settings();
        tooShort.sealDeadline = Duration.ofMillis(500);
        KubernetesRuntimeSettings cut = settings();
        cut.sealDeadline = Duration.ofMillis(1500);

        assertRefusedNaming(tooShort, "SPIRE_RUN_K8S_SEAL_DEADLINE");
        assertRefusedNaming(cut, "SPIRE_RUN_K8S_SEAL_DEADLINE");
    }

    @Test
    void aCanaryPortOutOfRangeIsRefusedNamingItsVariable() {
        KubernetesRuntimeSettings zero = settings();
        zero.canaryPort = 0;
        KubernetesRuntimeSettings high = settings();
        high.canaryPort = 65_536;

        assertRefusedNaming(zero, "SPIRE_RUN_K8S_SEAL_CANARY_PORT");
        assertRefusedNaming(high, "SPIRE_RUN_K8S_SEAL_CANARY_PORT");
    }
}
