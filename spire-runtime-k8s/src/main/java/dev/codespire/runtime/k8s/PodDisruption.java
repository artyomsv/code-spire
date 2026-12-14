package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodCondition;
import io.fabric8.kubernetes.api.model.PodStatus;
import java.util.Optional;

/**
 * Whether the cluster took a pod away, and why: an eviction, a drained or lost node, a preemption, a full volume.
 * The agent it killed on the way did not fail, so its exit code must not be the run's outcome.
 *
 * <p>The {@code DisruptionTarget} condition names the cause when the control plane or the kubelet set it; a pod
 * reason names it otherwise. A container's own reason ({@code OOMKilled}) is the container's doing and is not read.
 */
final class PodDisruption {

    private static final String DISRUPTION_TARGET = "DisruptionTarget";

    private static final String TRUE = "True";

    private PodDisruption() {
    }

    /** The cluster's reason, or empty when nothing disrupted the pod; its own deadline is not a disruption. */
    static Optional<String> reasonOf(Pod pod) {
        PodStatus status = pod.getStatus();
        if (status == null) {
            return Optional.empty();
        }
        if (status.getConditions() != null) {
            for (PodCondition condition : status.getConditions()) {
                if (DISRUPTION_TARGET.equals(condition.getType()) && TRUE.equals(condition.getStatus())) {
                    return Optional.of(isBlank(condition.getReason()) ? DISRUPTION_TARGET : condition.getReason());
                }
            }
        }
        String reason = status.getReason();
        return isBlank(reason) || UnitOutcome.DEADLINE_EXCEEDED.equals(reason) ? Optional.empty() : Optional.of(reason);
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }
}
