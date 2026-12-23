package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.net.HttpURLConnection;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * A failed API server call as a run's failure detail may carry it: the HTTP code and the Status reason only.
 *
 * <p>fabric8's own message is raw client output: the API server's URL, the request path and the whole Status
 * object. It is never put into a detail that is stored and shown on the run row. A full namespace is named
 * {@code quota_exceeded}, because its bare 403 reads like a missing permission.
 */
final class ApiServerFault {

    /** A Status reason is a CamelCase word ("ServiceUnavailable"); anything else is not carried. */
    private static final Pattern REASON = Pattern.compile("[A-Za-z]{1,64}");

    /** The quota admission plugin's words; a Forbidden with them is a full namespace, not a missing permission. */
    private static final String QUOTA_TEXT = "exceeded quota";

    private static final String QUOTA_EXCEEDED = "quota_exceeded";

    private ApiServerFault() {
    }

    /** The exception the arm throws to the worker for a failed call: what failed, and the answer; no cause. */
    static RuntimeCallFailedException failed(String what, KubernetesClientException fault) {
        String message = what + ": " + describe(fault);
        return isQuota(fault) ? RuntimeCallFailedException.quotaFull(message) : new RuntimeCallFailedException(message);
    }

    static String describe(KubernetesClientException fault) {
        int code = fault.getCode();
        if (code <= 0) {
            return "the API server could not be reached";
        }
        String reason = fault.getStatus() == null ? null : fault.getStatus().getReason();
        List<String> named = new ArrayList<>();
        if (reason != null && REASON.matcher(reason).matches()) {
            named.add(reason);
        }
        if (isQuota(fault)) {
            named.add(QUOTA_EXCEEDED);
        }
        return "the API server answered " + code + (named.isEmpty() ? "" : " (" + String.join(", ", named) + ")");
    }

    /** Read from the Status message, of which nothing is carried: it names the quota and the namespace's use. */
    static boolean isQuota(KubernetesClientException fault) {
        String message = fault.getStatus() == null ? null : fault.getStatus().getMessage();
        return fault.getCode() == HttpURLConnection.HTTP_FORBIDDEN && message != null && message.contains(QUOTA_TEXT);
    }
}
