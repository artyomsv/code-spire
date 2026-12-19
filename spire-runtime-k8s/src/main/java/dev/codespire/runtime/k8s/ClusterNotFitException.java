package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.client.KubernetesClientException;

/**
 * The cluster cannot run review units safely, and why (M5-FR-38). The reason is one of the constants here; the detail
 * is the code and reason of an API refusal, or a probe's own line. It never carries fabric8's text, and it has no
 * cause, so a log of it names no endpoint and no raw reply.
 */
public final class ClusterNotFitException extends RuntimeException {

    public static final String KUBERNETES_TOO_OLD = "kubernetes_too_old";
    public static final String PERMISSION_MISSING = "permission_missing";
    public static final String PERMISSION_EXCESS = "permission_excess";
    public static final String RUN_NAMESPACE_MISSING = "run_namespace_missing";
    public static final String DEFAULT_DENY_MISSING = "default_deny_missing";
    public static final String EGRESS_NOT_ENFORCED = "egress_not_enforced";
    public static final String CANARY_UNREACHABLE = "canary_unreachable";
    public static final String INGRESS_NOT_ENFORCED = "ingress_not_enforced";
    public static final String NO_STORAGE_CLASS = "no_storage_class";
    public static final String SELF_CHECK_UNFINISHED = "self_check_unfinished";

    private final String reason;

    private final String detail;

    /** Public so the worker's startup check can be tested with a refusal of each reason; the arm alone throws it. */
    public ClusterNotFitException(String reason, String detail) {
        super(reason + ": " + detail, null, false, true);
        this.reason = reason;
        this.detail = detail;
    }

    /** A step that could not finish; a refused API call is named by its code and reason only. */
    static ClusterNotFitException unfinished(String what, RuntimeException failure) {
        String answer = failure instanceof KubernetesClientException refused
                ? ApiServerFault.describe(refused)
                : "it failed with " + failure.getClass().getSimpleName();
        return new ClusterNotFitException(SELF_CHECK_UNFINISHED, what + ": " + answer);
    }

    public String reason() {
        return reason;
    }

    public String detail() {
        return detail;
    }
}
