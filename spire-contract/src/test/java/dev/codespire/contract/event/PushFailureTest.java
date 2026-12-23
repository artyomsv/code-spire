package dev.codespire.contract.event;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class PushFailureTest {
    @Test
    void wireRebuildsCarryOnlySafeCategoriesAndNeverAuthorizeABuildRetry() {
        for (String value : List.of("POLICY", "ACCESS", "INTERNAL", "UNKNOWN", "TEST-secret")) {
            RunResult.RunFailed failure = new RunResult.RunFailed("TEST-run", "PUSH_REJECTED", value, true, null, List.of())
                    .withUsage(Map.of("INPUT", 7L)).withEgress(List.of());
            assertFalse(failure.retryable());
            assertEquals(value.startsWith("TEST") ? "UNKNOWN" : value, failure.detail());
        }
        assertFalse(PushFailure.detail("PUSH_FAILED", "TEST-secret").contains("TEST-secret"));
        assertFalse(PushFailure.detail("REMOTE_HEAD_MOVED", "TEST-secret").contains("TEST-secret"));
    }
}
