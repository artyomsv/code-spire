package dev.codespire.runtime.k8s;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Legal names and labels for one sign-in pod and its policy. A unit id can hold any character and be long, so the
 * names carry a 16-hex digest of it, as a run unit's do; the id itself appears only in an annotation.
 */
final class SignInNames {

    /** The value of {@link UnitNames#ROLE_LABEL} on a sign-in pod and its policy. */
    static final String ROLE = "sign-in";

    /** Its value is the digest of the unit id; the policy selects the pod by it. */
    static final String SIGN_IN_LABEL = "dev.codespire/sign-in";

    /** Its value is the unit id as given. */
    static final String ID_ANNOTATION = "dev.codespire/sign-in-id";

    private static final String PREFIX = "signin-";

    private SignInNames() {
    }

    /** The pod's name, which is also its policy's name. */
    static String pod(String unitId) {
        return PREFIX + UnitNames.digest(unitId);
    }

    static Map<String, String> labels(String unitId) {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put(SIGN_IN_LABEL, UnitNames.digest(unitId));
        labels.put(UnitNames.ROLE_LABEL, ROLE);
        return Map.copyOf(labels);
    }
}
