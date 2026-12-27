package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodCondition;
import java.time.Duration;
import java.util.Optional;

/**
 * How long one start waits for the scheduler to find a node for a pod, before the unit is moved ({@link NodeSearch}).
 * One instance for each wait, as {@link ImagePullWait}.
 *
 * <p>Room can come free in a moment, so a refusal counts only once it has lasted for the whole limit. Only a pod that has
 * no node counts: one that has a node may already run something, and is never moved.
 */
final class FullNodeWait {

    static final Duration LIMIT = Duration.ofSeconds(60);

    private static final String SCHEDULED = "PodScheduled";
    private static final String UNSCHEDULABLE = "Unschedulable";

    /** Null for a wait that never gives up. */
    private final Duration limit;

    /** When the scheduler was first seen to refuse the pod, in nanoseconds of the caller's clock; null when it does not. */
    private Long since;

    private FullNodeWait(Duration limit) {
        this.limit = limit;
    }

    static FullNodeWait of(Duration limit) {
        return new FullNodeWait(limit);
    }

    static FullNodeWait never() {
        return new FullNodeWait(null);
    }

    /** The scheduler's message, once it has refused {@code pod} for the whole limit. */
    Optional<String> over(Pod pod, long nowNanos) {
        Optional<String> refused = unplaced(pod);
        if (refused.isEmpty()) {
            since = null;
            return Optional.empty();
        }
        if (since == null) {
            since = nowNanos;
        }
        return limit != null && nowNanos - since >= limit.toNanos() ? refused : Optional.empty();
    }

    /** What the scheduler says about a pod it can place nowhere; empty for a pod with a node, or with a container. */
    static Optional<String> unplaced(Pod pod) {
        if (pod.getSpec().getNodeName() != null || !UnitStartFailure.statuses(pod).isEmpty()
                || pod.getStatus() == null || pod.getStatus().getConditions() == null) {
            return Optional.empty();
        }
        return pod.getStatus().getConditions().stream().filter(FullNodeWait::isRefusal).findFirst()
                .map(condition -> condition.getMessage() == null ? UNSCHEDULABLE : condition.getMessage());
    }

    private static boolean isRefusal(PodCondition condition) {
        return SCHEDULED.equals(condition.getType()) && "False".equals(condition.getStatus())
                && UNSCHEDULABLE.equals(condition.getReason());
    }

    /**
     * {@code headline}, with the full node named first when that is why {@code pod} did not start. By the scheduler's own
     * words for a node's requests and its pod count: it also refuses a pod for its disk, and that is not a full node.
     */
    static String named(String headline, Pod pod) {
        boolean isFull = unplaced(pod).filter(message -> message.contains("Insufficient ")
                || message.contains("Too many pods")).isPresent();
        return isFull ? "no node with room was found for the pod " + pod.getMetadata().getName() + ": " + headline
                : headline;
    }
}
