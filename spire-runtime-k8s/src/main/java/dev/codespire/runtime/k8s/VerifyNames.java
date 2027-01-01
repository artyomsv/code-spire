package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.HasMetadata;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/**
 * The names and labels of one verify attempt's objects. Each carries the unit's label, so the unit's park and release
 * reach it, and the attempt's label, so one attempt is removed without another.
 */
final class VerifyNames {
    /** On every object of a verify attempt: the first 8 hex digits of the attempt id's digest. */
    static final String ATTEMPT_LABEL = "dev.codespire/verify-attempt";
    /** The pod that holds the forge credential and rebuilds the checkpoint. */
    static final String PREPARE_ROLE = "verify-prepare";
    /** The pod that runs the checks: code the agent wrote, and no credential. */
    static final String CHECKS_ROLE = "verify";
    /** The pod through which the checks reach the hosts an administrator opened: no code and no credential. */
    static final String WEB_ROLE = "verify-web";
    static final String CLAIM_ROLE = "verify-workspace";
    static final String PREPARE = "prepare";
    static final String CHECK_PREFIX = "check-";
    static final String WORKSPACE_VOLUME = "workspace";
    static final String TMP_VOLUME = "verify-tmp";
    private static final int ATTEMPT_CHARS = 8;

    private VerifyNames() {
    }

    static String attempt(UUID attemptId) {
        return UnitNames.digest(attemptId.toString()).substring(0, ATTEMPT_CHARS);
    }

    /** The claim's name, and the start of every other name of the attempt. */
    static String claim(String runId, UUID attemptId) {
        return UnitNames.anchor(runId) + "-verify-" + attempt(attemptId);
    }

    static String preparePod(String runId, UUID attemptId) {
        return claim(runId, attemptId) + "-prepare";
    }

    static String checksPod(String runId, UUID attemptId) {
        return claim(runId, attemptId) + "-checks";
    }

    static String webPod(String runId, UUID attemptId) {
        return claim(runId, attemptId) + "-web";
    }

    static String webSecret(String runId, UUID attemptId) {
        return webSecretOf(runId, attempt(attemptId));
    }

    /** @param attempt the attempt's label, for a caller that knows it only from another object of the attempt */
    static String webSecretOf(String runId, String attempt) {
        return UnitNames.environmentSecret(runId, UnitNames.VERIFY_WEB_SECRET) + "-" + attempt;
    }

    /** The login for the images of the checks. The kubelet uses it; no container reads it. */
    static String pullSecret(String runId, UUID attemptId) {
        return pullSecretOf(runId, attempt(attemptId));
    }

    /** @param attempt as in {@link #webSecretOf} */
    static String pullSecretOf(String runId, String attempt) {
        return UnitNames.anchor(runId) + "-verify-pull-" + attempt;
    }

    static String policyOf(String podName) {
        return podName + "-policy";
    }

    static String secret(String runId, UUID attemptId) {
        return secretOf(runId, attempt(attemptId));
    }

    /** @param attempt as in {@link #webSecretOf} */
    static String secretOf(String runId, String attempt) {
        return UnitNames.environmentSecret(runId, UnitNames.VERIFY_SECRET) + "-" + attempt;
    }

    static String check(int index) {
        return CHECK_PREFIX + index;
    }

    static Map<String, String> labels(VerifyUnit unit, String role) {
        Map<String, String> labels = new LinkedHashMap<>(UnitNames.labels(unit.runId(), role));
        labels.put(ATTEMPT_LABEL, attempt(unit.attemptId()));
        return Map.copyOf(labels);
    }

    /** The attempt an object belongs to, or null for an object that is no part of a verify. */
    static String attemptOf(HasMetadata object) {
        Map<String, String> labels = object.getMetadata().getLabels();
        return labels == null ? null : labels.get(ATTEMPT_LABEL);
    }
}
