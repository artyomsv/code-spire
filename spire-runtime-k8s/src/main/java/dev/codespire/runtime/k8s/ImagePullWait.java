package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.ContainerState;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.Pod;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;

/**
 * How long one start waits for an image that does not come (M5-FR-21). One instance for each wait. A proxy
 * pod that is made again keeps the instance of the first one: the registry is the same.
 *
 * <p>A registry that is away for a moment must not fail a run, so a pull problem counts only once it has lasted for
 * {@link #LIMIT}: about four attempts of the kubelet's back-off. The waiting reason changes between attempts, so the
 * time runs on until that container starts. An image name that cannot be parsed never heals, so it counts at once.
 */
final class ImagePullWait {

    static final Duration LIMIT = Duration.ofSeconds(120);

    private static final String INVALID_NAME = "InvalidImageName";

    private final Duration limit;

    /** When each container first had a pull problem, in nanoseconds of the caller's clock. */
    private final Map<String, Long> firstSeen = new HashMap<>();

    ImagePullWait(Duration unitStartTimeout) {
        this.limit = unitStartTimeout.compareTo(LIMIT) < 0 ? unitStartTimeout : LIMIT;
    }

    /** True when a container of {@code pod} waits for its image now, and has for the whole limit. */
    boolean isOver(Pod pod, long nowNanos) {
        for (ContainerStatus status : UnitStartFailure.statuses(pod)) {
            if (isOver(status, nowNanos)) {
                return true;
            }
        }
        return false;
    }

    /** As above, for one container. */
    boolean isOver(ContainerStatus status, long nowNanos) {
        ContainerState state = status.getState();
        if (state == null) {
            return false;
        }
        if (state.getWaiting() == null) {
            firstSeen.remove(status.getName());
            return false;
        }
        String reason = state.getWaiting().getReason();
        if (reason == null || !UnitStartFailure.IMAGE_REASONS.contains(reason)) {
            return false;
        }
        long since = firstSeen.computeIfAbsent(status.getName(), name -> nowNanos);
        return INVALID_NAME.equals(reason) || nowNanos - since >= limit.toNanos();
    }
}
