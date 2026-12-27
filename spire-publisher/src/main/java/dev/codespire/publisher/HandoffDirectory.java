package dev.codespire.publisher;

import java.util.Map;

/** Where the bundles of a run are, and how long one may be. */
final class HandoffDirectory {

    static final String VARIABLE = "SPIRE_HANDOFF_DIR";
    static final String DEFAULT = "/handoff";

    private static final String MAX_BYTES = "SPIRE_BUNDLE_MAX_BYTES";

    /** The run worker always names a cap; this one is for a container that it did not. */
    private static final long DEFAULT_MAX_BYTES = 256L * 1024 * 1024;

    private HandoffDirectory() {
    }

    static long maxBundleBytes(Map<String, String> env) {
        String cap = env.get(MAX_BYTES);
        return cap == null || cap.isBlank() ? DEFAULT_MAX_BYTES : Long.parseLong(cap);
    }
}
