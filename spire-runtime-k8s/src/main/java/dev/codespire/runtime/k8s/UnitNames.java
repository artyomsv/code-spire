package dev.codespire.runtime.k8s;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Legal Kubernetes object names and labels for one run unit. A run id holds colons and slashes and can be long,
 * so every name carries a 16-hex digest of it instead. The full run id appears only in an annotation.
 */
final class UnitNames {

    static final String UNIT_LABEL = "dev.codespire/unit";
    static final String ROLE_LABEL = "dev.codespire/role";
    static final String RUN_ID_ANNOTATION = "dev.codespire/run-id";
    /**
     * On the anchor of a held build, as an annotation whose value is the publication binding; on its claim, as a label.
     * Its presence is the hold: a damaged value keeps the work and permits nothing.
     */
    static final String HOLD_KEY = "dev.codespire/publication-hold";
    /** On the anchor, the one permit whose publisher pod was made, or was about to be. */
    static final String PERMIT_ANNOTATION = "dev.codespire/publication-permit";

    /** Every environment Secret a unit can have, in a fixed order. */
    static final List<String> ENVIRONMENT_ROLES =
            List.of("fetch", "agent", "publisher", "model", "egress", "fetchproxy");

    /** The environment of the web proxy, which only a unit with {@code web} has. */
    static final String WEB_SECRET = "web";
    /** The environment of a verify's prepare pod: the forge's read credential, which is the one that can push. */
    static final String VERIFY_SECRET = "verify";
    /** The configuration of a verify's web proxy: which hosts its checks may open. It holds no credential. */
    static final String VERIFY_WEB_SECRET = "verify-web";
    private static final List<String> LATER_ROLES = List.of(WEB_SECRET, VERIFY_SECRET, VERIFY_WEB_SECRET);

    private UnitNames() {
    }

    static String digest(String runId) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(runId.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();
            for (int i = 0; i < 8; i++) {
                hex.append(String.format("%02x", hash[i]));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 is always present", e);
        }
    }

    static String anchor(String runId) {
        return "unit-" + digest(runId);
    }

    static String unitPod(String runId) {
        return anchor(runId) + "-unit";
    }

    static String proxyPod(String runId) {
        return anchor(runId) + "-proxy";
    }

    static String webPod(String runId) {
        return anchor(runId) + "-web";
    }

    static String webPolicy(String runId) {
        return anchor(runId) + "-web-policy";
    }

    static String toWebPolicy(String runId) {
        return anchor(runId) + "-to-web-policy";
    }

    /** The pod that pushes a run's work after its agent's pod has ended. */
    static String publisherPod(String runId) {
        return anchor(runId) + "-publish";
    }

    /** The pod that gates a held build's work after its agent's pod has ended. It never pushes. */
    static String gatePod(String runId) {
        return anchor(runId) + "-gate";
    }

    static String publisherPolicy(String runId) {
        return anchor(runId) + "-publish-policy";
    }

    static String handoffClaim(String runId) {
        return anchor(runId) + "-handoff";
    }

    static String unitPolicy(String runId) {
        return anchor(runId) + "-unit-policy";
    }

    static String proxyPolicy(String runId) {
        return anchor(runId) + "-proxy-policy";
    }

    static String environmentSecret(String runId, String role) {
        if (!ENVIRONMENT_ROLES.contains(role) && !LATER_ROLES.contains(role)) {
            throw new IllegalArgumentException("not an environment role: " + role);
        }
        return anchor(runId) + "-env-" + role;
    }

    static String inputsSecret(String runId) {
        return anchor(runId) + "-inputs";
    }

    static List<String> secretNames(String runId) {
        List<String> names = new ArrayList<>();
        for (String role : ENVIRONMENT_ROLES) {
            names.add(environmentSecret(runId, role));
        }
        names.add(inputsSecret(runId));
        return List.copyOf(names);
    }

    /** Every Secret of a unit's own pods, the web proxy's included. {@link VerifySecrets} adds those of its verifies. */
    static List<String> everySecretName(String runId) {
        List<String> names = new ArrayList<>(secretNames(runId));
        names.add(environmentSecret(runId, WEB_SECRET));
        return List.copyOf(names);
    }

    /** What every verify of a run used up to 0.3.6: a worker that was replaced during a verify may have left them. */
    static List<String> sharedVerifySecrets(String runId) {
        return List.of(environmentSecret(runId, VERIFY_SECRET), environmentSecret(runId, VERIFY_WEB_SECRET));
    }

    static Map<String, String> labels(String runId, String role) {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put(UNIT_LABEL, digest(runId));
        labels.put(ROLE_LABEL, role);
        return Map.copyOf(labels);
    }
}
