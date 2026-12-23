package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClientException;
import org.junit.jupiter.api.Test;

/** A failed API call as a run's failure detail carries it: a code, a reason, and never the server's own text. */
class ApiServerFaultTest {

    private static KubernetesClientException forbidden(String message) {
        return new KubernetesClientException(new StatusBuilder().withCode(403).withReason("Forbidden")
                .withMessage(message).build());
    }

    @Test
    void aQuotaRefusalIsNamedWithoutTheQuotasOwnText() {
        assertEquals("the API server answered 403 (Forbidden, quota_exceeded)", ApiServerFault.describe(
                forbidden("pods \"TEST-pod\" is forbidden: exceeded quota: TEST-quota, requested: pods=1")));
    }

    @Test
    void anyOtherRefusalKeepsItsCodeAndReasonOnly() {
        assertEquals("the API server answered 403 (Forbidden)",
                ApiServerFault.describe(forbidden("TEST-raw-status-message")));
    }

    @Test
    void onlyAQuotaRefusalIsAFullQuota() {
        assertTrue(ApiServerFault.failed("TEST", forbidden("exceeded quota: TEST-quota")).isQuotaFull());
        assertFalse(ApiServerFault.failed("TEST", forbidden("TEST-raw-status-message")).isQuotaFull());
        assertFalse(ApiServerFault.failed("TEST", new KubernetesClientException("TEST-no-status")).isQuotaFull());
    }

    @Test
    void aRefusalWithNoMessageIsNoQuota() {
        assertEquals("the API server answered 403 (Forbidden)", ApiServerFault.describe(forbidden(null)));
    }
}
