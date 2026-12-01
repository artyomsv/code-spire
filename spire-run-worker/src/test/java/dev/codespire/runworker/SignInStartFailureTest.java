package dev.codespire.runworker;

import dev.codespire.runtime.RuntimeCallFailedException;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A failed start is logged with the arm's own reason (final review of PR #467, Important 1), and with nothing of an
 * exception the arm did not build.
 */
class SignInStartFailureTest {

    @Test
    void anArmFailureIsLoggedWithItsReason() {
        Map<String, String> fields = SignInStartFailure.fields("TEST-sign-in",
                new RuntimeCallFailedException("network_policy_not_enforced: TEST-detail"));

        assertEquals(Map.of(SignInStartFailure.SIGN_IN_ID, "TEST-sign-in",
                FieldedLog.EXCEPTION_CLASS, "RuntimeCallFailedException",
                SignInStartFailure.REASON, "network_policy_not_enforced: TEST-detail"), fields);
    }

    @Test
    void anArmRefusalIsLoggedWithItsReason() {
        Map<String, String> fields = SignInStartFailure.fields("TEST-sign-in",
                new UnsupportedOperationException("the sign-in image is not pinned"));

        assertEquals("the sign-in image is not pinned", fields.get(SignInStartFailure.REASON));
    }

    @Test
    void anOwnedStartFailureIsLoggedWithItsToken() {
        Map<String, String> fields = SignInStartFailure.fields("TEST-sign-in",
                new dev.codespire.runtime.SignInStartFailed("image_unavailable", "TEST-detail"));

        assertEquals("image_unavailable: TEST-detail", fields.get(SignInStartFailure.REASON));
    }

    @Test
    void anyOtherExceptionIsNamedByItsClassOnly() {
        Map<String, String> fields = SignInStartFailure.fields("TEST-sign-in",
                new IllegalStateException("TEST-raw-client-reply"));

        assertEquals(Map.of(SignInStartFailure.SIGN_IN_ID, "TEST-sign-in",
                FieldedLog.EXCEPTION_CLASS, "IllegalStateException"), fields);
    }
}
