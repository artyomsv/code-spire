package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.util.regex.Pattern;

/**
 * A failed API server call as a run's failure detail may carry it: the HTTP code and the Status reason only.
 *
 * <p>fabric8's own message is raw client output: the API server's URL, the request path and the whole Status
 * object. It is never put into a detail that is stored and shown on the run row.
 */
final class ApiServerFault {

    /** A Status reason is a CamelCase word ("ServiceUnavailable"); anything else is not carried. */
    private static final Pattern REASON = Pattern.compile("[A-Za-z]{1,64}");

    private ApiServerFault() {
    }

    /** The exception the arm throws to the worker for a failed call: what failed, and the answer; no cause. */
    static RuntimeCallFailedException failed(String what, KubernetesClientException fault) {
        return new RuntimeCallFailedException(what + ": " + describe(fault));
    }

    static String describe(KubernetesClientException fault) {
        int code = fault.getCode();
        if (code <= 0) {
            return "the API server could not be reached";
        }
        String reason = fault.getStatus() == null ? null : fault.getStatus().getReason();
        if (reason == null || !REASON.matcher(reason).matches()) {
            return "the API server answered " + code;
        }
        return "the API server answered " + code + " (" + reason + ")";
    }
}
