package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodCondition;
import io.fabric8.kubernetes.api.model.PodStatus;
import java.util.Optional;

/**
 * Whether the cluster took a pod away, and why: an eviction, a drained or lost node, a preemption.
 * The agent it killed on the way did not fail, so its exit code must not be the run's outcome.
 *
 * <p>One eviction is the unit's own doing: the kubelet evicts a pod that writes past the size limit of its own volume.
 * A new pod would do the same, so it is no disruption and the agent's exit stays the outcome.
 *
 * <p>The {@code DisruptionTarget} condition names the cause when the control plane or the kubelet set it; a pod
 * reason names it otherwise. A container's own reason ({@code OOMKilled}) is the container's doing and is not read.
 */
final class PodDisruption {

    private static final String DISRUPTION_TARGET = "DisruptionTarget";

    private static final String TRUE = "True";

    /** How the kubelet's eviction message starts when the pod passed the size limit of its own volume. */
    private static final String OWN_VOLUME_FULL = "Usage of EmptyDir volume";

    private PodDisruption() {
    }

    /** The cluster's reason, or empty when nothing disrupted the pod; its own deadline is not a disruption. */
    static Optional<String> reasonOf(Pod pod) {
        PodStatus status = pod.getStatus();
        if (status == null || overfilledItsVolume(pod)) {
            return Optional.empty();
        }
        Optional<PodCondition> target = targetOf(status);
        if (target.isPresent()) {
            String named = target.orElseThrow().getReason();
            return Optional.of(isBlank(named) ? DISRUPTION_TARGET : named);
        }
        String reason = status.getReason();
        return isBlank(reason) || UnitOutcome.DEADLINE_EXCEEDED.equals(reason) ? Optional.empty() : Optional.of(reason);
    }

    /** Whether the kubelet evicted the pod because it wrote past the size limit of one of its own volumes. */
    static boolean overfilledItsVolume(Pod pod) {
        PodStatus status = pod.getStatus();
        return status != null && (namesItsVolume(status.getMessage())
                || targetOf(status).map(PodCondition::getMessage).filter(PodDisruption::namesItsVolume).isPresent());
    }

    private static boolean namesItsVolume(String message) {
        return message != null && message.contains(OWN_VOLUME_FULL);
    }

    private static Optional<PodCondition> targetOf(PodStatus status) {
        if (status.getConditions() == null) {
            return Optional.empty();
        }
        return status.getConditions().stream()
                .filter(condition -> DISRUPTION_TARGET.equals(condition.getType()) && TRUE.equals(condition.getStatus()))
                .findFirst();
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }
}
