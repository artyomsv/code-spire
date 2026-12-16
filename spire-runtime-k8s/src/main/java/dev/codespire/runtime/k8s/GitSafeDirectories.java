package dev.codespire.runtime.k8s;

import dev.codespire.runtime.Mount;
import dev.codespire.runtime.RunUnitSpec;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Git's {@code safe.directory} for the agent, as environment entries of its Secret. The kubelet creates an emptyDir as
 * {@code root:root 0777}, and init clones into it as the unit user (1001), so the work tree's top directory belongs
 * to root while the agent runs as 1001: git refuses every command there as "dubious ownership" (measured on kind;
 * every review run's transcript showed it, and the agent retried with {@code git -c safe.directory=...}). Docker
 * needs none: a named volume takes the image's own {@code /workspace} owner. A non-root container cannot change the
 * owner, so the arm names the directories init wrote as safe. Only those: a wildcard would also trust a repository
 * the agent finds anywhere else.
 */
final class GitSafeDirectories {

    static final String COUNT = "GIT_CONFIG_COUNT";
    static final String KEY_PREFIX = "GIT_CONFIG_KEY_";
    static final String VALUE_PREFIX = "GIT_CONFIG_VALUE_";
    static final String SAFE_DIRECTORY = "safe.directory";

    private GitSafeDirectories() {
    }

    /**
     * The agent's environment with the safe directories added: one per agent mount of a volume init writes, the inputs
     * aside. An environment that already sets {@link #COUNT} is returned as it is, since a second count would renumber
     * its own entries.
     */
    static Map<String, String> addedTo(Map<String, String> environment, RunUnitSpec spec) {
        List<String> paths = clonePaths(spec);
        if (paths.isEmpty() || environment.containsKey(COUNT)) {
            return environment;
        }
        Map<String, String> added = new LinkedHashMap<>(environment);
        added.put(COUNT, String.valueOf(paths.size()));
        for (int i = 0; i < paths.size(); i++) {
            added.put(KEY_PREFIX + i, SAFE_DIRECTORY);
            added.put(VALUE_PREFIX + i, paths.get(i));
        }
        return added;
    }

    private static List<String> clonePaths(RunUnitSpec spec) {
        Set<String> written = new LinkedHashSet<>();
        for (Mount mount : spec.init().mounts()) {
            boolean inputs = spec.inputs() != null && spec.inputs().volume().equals(mount.volume());
            if (!mount.readOnly() && !inputs) {
                written.add(mount.volume());
            }
        }
        Set<String> paths = new LinkedHashSet<>();
        for (Mount mount : spec.agent().mounts()) {
            if (written.contains(mount.volume())) {
                paths.add(mount.path());
            }
        }
        return List.copyOf(paths);
    }
}
