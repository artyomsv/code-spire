package dev.codespire.runtime.k8s;

import dev.codespire.runtime.VerifyUnitSpec;
import io.fabric8.kubernetes.api.model.ObjectMeta;
import io.fabric8.kubernetes.api.model.ObjectMetaBuilder;
import io.fabric8.kubernetes.api.model.OwnerReference;
import java.util.Map;
import java.util.UUID;

/** What every builder of a verify attempt's objects needs together: the attempt, the arm's configuration and the anchor. */
record VerifyUnit(VerifyUnitSpec spec, KubernetesRuntimeConfig config, OwnerReference anchor) {
    String runId() {
        return spec.runId();
    }

    UUID attemptId() {
        return spec.attemptId();
    }

    String namespace() {
        return config.namespace();
    }

    String preparePod() {
        return VerifyNames.preparePod(runId(), attemptId());
    }

    String checksPod() {
        return VerifyNames.checksPod(runId(), attemptId());
    }

    String webPod() {
        return VerifyNames.webPod(runId(), attemptId());
    }

    /** Owned by the anchor, so a release of the build removes what a verify left. {@link PullSecret} has another owner. */
    ObjectMeta metadata(String name, String role) {
        return new ObjectMetaBuilder()
                .withName(name)
                .withNamespace(namespace())
                .withLabels(VerifyNames.labels(this, role))
                .withAnnotations(Map.of(UnitNames.RUN_ID_ANNOTATION, runId()))
                .withOwnerReferences(anchor)
                .build();
    }
}
