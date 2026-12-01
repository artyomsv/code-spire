package dev.codespire.runworker;

import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.SignInStartFailed;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * The log fields of a sign-in whose unit could not be started: the sign-in, the exception's class, and the arm's own
 * reason when the arm named one. On Kubernetes that reason is how a misconfiguration shows (a cluster that enforces no
 * policy, an old publisher image, a quota refusal); without it every one of them read as the same class name.
 */
final class SignInStartFailure {

    static final String SIGN_IN_ID = "signInId";

    static final String REASON = "reason";

    private SignInStartFailure() {
    }

    static Map<String, String> fields(String signInId, RuntimeException failed) {
        Map<String, String> fields = new LinkedHashMap<>();
        fields.put(SIGN_IN_ID, signInId);
        fields.put(FieldedLog.EXCEPTION_CLASS, failed.getClass().getSimpleName());
        reasonOf(failed).ifPresent(reason -> fields.put(REASON, reason));
        return fields;
    }

    /**
     * Only the two exceptions an arm builds itself carry text that is safe to log: a {@link RuntimeCallFailedException}
     * names the call and the API's code and reason, never the client library's text or a credential, and an arm's
     * refusal is an {@link UnsupportedOperationException} with its own sentence. Any other exception's message may
     * quote a client's raw reply, so it is never read.
     */
    static Optional<String> reasonOf(RuntimeException failed) {
        if (failed instanceof SignInStartFailed owned) {
            // Built by the arm: a reason token and a detail that never carries a credential.
            return Optional.of(owned.reason() + ": " + owned.getMessage());
        }
        if (failed instanceof RuntimeCallFailedException || failed instanceof UnsupportedOperationException) {
            return Optional.ofNullable(failed.getMessage());
        }
        return Optional.empty();
    }
}
