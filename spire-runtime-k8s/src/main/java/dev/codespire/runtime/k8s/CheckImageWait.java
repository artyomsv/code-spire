package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.ContainerState;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.Pod;
import java.time.Duration;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * How long the checks pod waits for the image of the check whose turn it is. Each check can have an image of its own, and
 * the kubelet pulls it only when the checks before it have passed. One instance for each wait.
 *
 * <p>Two limits. A pull that the registry refuses, or an image that is not there, is over after the limit of
 * {@link ImagePullWait}. A registry that does not answer gives no reason at all: the kubelet says the same as for a
 * container that waits for its turn. So the turn itself is counted, for at most the start timeout of a unit.
 *
 * <p>The image of the seal is the publisher's and not a check's: it never counts here.
 */
final class CheckImageWait {
    private final int checks;
    private final Duration silence;
    private final ImagePullWait refusals;
    /** When each check's turn began, in nanoseconds of the caller's clock. */
    private final Map<String, Long> turns = new HashMap<>();

    CheckImageWait(int checks, Duration unitStartTimeout) {
        this.checks = checks;
        this.silence = unitStartTimeout;
        this.refusals = new ImagePullWait(unitStartTimeout);
    }

    /** True when a check whose turn it is has waited for its image for as long as it may. */
    boolean isOver(Pod pod, long nowNanos) {
        Optional<ContainerStatus> waiting = waiting(pod);
        if (waiting.isEmpty()) {
            return false;
        }
        ContainerStatus check = waiting.orElseThrow();
        long since = turns.computeIfAbsent(check.getName(), name -> nowNanos);
        return refusals.isOver(check, nowNanos) || nowNanos - since >= silence.toNanos();
    }

    boolean isWaiting(Pod pod) {
        return waiting(pod).isPresent();
    }

    /** The check whose turn it is, when its container does not exist yet and nothing says that it never can. */
    private Optional<ContainerStatus> waiting(Pod pod) {
        if (checks == 0 || !hasPassed(VerifyReport.statusOf(pod, PodSupport.SEAL).orElse(null))) {
            return Optional.empty();
        }
        for (int index = 0; index < checks; index++) {
            ContainerStatus check = VerifyReport.statusOf(pod, VerifyNames.check(index)).orElse(null);
            if (!hasPassed(check)) {
                return Optional.ofNullable(check).filter(CheckImageWait::isWithoutAContainer);
            }
        }
        return Optional.empty();
    }

    /** @param container null for one that the kubelet has not reported */
    private static boolean hasPassed(ContainerStatus container) {
        return Optional.ofNullable(container).map(ContainerStatus::getState).map(ContainerState::getTerminated)
                .filter(ended -> Integer.valueOf(0).equals(ended.getExitCode())).isPresent();
    }

    private static boolean isWithoutAContainer(ContainerStatus check) {
        ContainerState state = check.getState();
        return state != null && state.getWaiting() != null
                && !UnitStartFailure.CONFIG_REASONS.contains(String.valueOf(state.getWaiting().getReason()));
    }
}
