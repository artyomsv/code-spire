package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RunUnitSpec;
import io.fabric8.kubernetes.api.model.OwnerReference;

/** What every builder of a unit's objects needs together: the unit, the arm's configuration and the anchor. */
record UnitContext(RunUnitSpec spec, KubernetesRuntimeConfig config, OwnerReference anchor) {

    String runId() {
        return spec.runId();
    }

    String namespace() {
        return config.namespace();
    }
}
