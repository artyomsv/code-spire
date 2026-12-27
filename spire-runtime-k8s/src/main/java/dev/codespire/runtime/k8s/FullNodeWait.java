package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.PodCondition;
import java.time.Duration;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * How long one start waits for the scheduler to find a node for a pod, before the unit is moved ({@link NodeSearch}).
 * One instance for each pod: the web pod is watched while the proxy pod starts and after it, and its time goes on.
 *
 * <p>Room can come free in a moment, so a refusal counts only once it has lasted for the whole limit. Only a pod that has
 * no node and no container status counts: one that has a node may already run something, and never starts a move. The
 * unit's running proxy pods are then removed with it ({@link PairRemoval}).
 */
final class FullNodeWait {

    static final Duration LIMIT = Duration.ofSeconds(60);

    private static final String SCHEDULED = "PodScheduled";
    private static final String NOT_YET = "False";
    private static final String UNSCHEDULABLE = "Unschedulable";
    private static final String TOO_LITTLE_OF_A_RESOURCE = "Insufficient ";
    private static final String NO_POD_SLOT = "Too many pods";

    /** Null for a wait that never gives up. */
    private final Duration limit;

    /** After this moment, in nanoseconds of the caller's clock, the pod is left where it is. Asked when it matters. */
    private final LongSupplier lastMoment;

    /** When the scheduler was first seen to refuse the pod, in nanoseconds of the caller's clock; null when it does not. */
    private Long since;

    private FullNodeWait(Duration limit, LongSupplier lastMoment) {
        this.limit = limit;
        this.lastMoment = lastMoment;
    }

    static FullNodeWait of(Duration limit, LongSupplier lastMoment) {
        return new FullNodeWait(limit, lastMoment);
    }

    static FullNodeWait never() {
        return new FullNodeWait(null, null);
    }

    /**
     * The scheduler's message, once it has refused {@code pod} for the whole limit and before the last moment. Its time then
     * begins again, for a caller that removes nothing.
     */
    Optional<String> over(Pod pod, long nowNanos) {
        Optional<String> refused = unplaced(pod);
        if (refused.isEmpty()) {
            since = null;
            return Optional.empty();
        }
        if (since == null) {
            since = nowNanos;
        }
        boolean isRipe = limit != null && nowNanos - since >= limit.toNanos();
        if (!isRipe || lastMoment.getAsLong() - nowNanos < 0) {
            return Optional.empty();
        }
        since = null;
        return refused;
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
        return SCHEDULED.equals(condition.getType()) && NOT_YET.equals(condition.getStatus())
                && UNSCHEDULABLE.equals(condition.getReason());
    }

    /**
     * {@code headline}, with the full node named first when that is why {@code pod} did not start. By the scheduler's own
     * words for a node's requests and its pod count: it also refuses a pod for its disk, and that is not a full node.
     */
    static String named(String headline, Pod pod) {
        boolean isFull = unplaced(pod).filter(message -> message.contains(TOO_LITTLE_OF_A_RESOURCE)
                || message.contains(NO_POD_SLOT)).isPresent();
        return isFull ? "no node with room was found for the pod " + pod.getMetadata().getName() + ": " + headline
                : headline;
    }
}
