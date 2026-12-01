package dev.codespire.runtime.k8s;

import dev.codespire.runtime.SignInStep;
import dev.codespire.runtime.SignInStepSink;
import io.fabric8.kubernetes.api.model.ContainerState;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.Pod;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * The steps of one sign-in start, read from the pod the start's poll already reads. Each step is reported once and
 * never after a later one: a step two reads fell either side of is skipped, not reported late.
 *
 * <p>The pod gives no honest "pulling" signal: a container waiting on its image and one waiting on its sandbox show
 * the same reason. The seal and the courier run from the publisher image and only the sign-in container from the
 * agent image, so "courier started, sign-in waiting" is where that image's download sits
 * ({@link SignInStep#TOOL_STARTING}).
 */
final class SignInSteps {

    private final Consumer<SignInStep> sink;

    private int reached = -1;

    SignInSteps(Consumer<SignInStep> sink) {
        this.sink = SignInStepSink.guarded(Objects.requireNonNull(sink, "sink"));
    }

    /** Reports {@code step} when it is past every step reported so far; a sink that throws is logged and ignored. */
    void report(SignInStep step) {
        if (step.ordinal() <= reached) {
            return;
        }
        reached = step.ordinal();
        sink.accept(step);
    }

    /**
     * Reports, in order, every step this read of the pod proves. A placement and a passed seal stay in the pod's
     * status, so a read that comes late still proves them; a running seal and a starting tool are seen only while
     * they last.
     */
    void observe(Pod pod) {
        for (SignInStep step : SignInStep.values()) {
            if (shows(pod, step)) {
                report(step);
            }
        }
    }

    static boolean shows(Pod pod, SignInStep step) {
        return switch (step) {
            case UNIT_CREATED -> false;
            case PLACED -> isPlaced(pod);
            case SEAL_RUNNING -> isRunning(pod, SignInPod.SEAL);
            case SEAL_PASSED -> Integer.valueOf(0).equals(UnitStart.exitOf(pod, SignInPod.SEAL));
            case TOOL_STARTING -> isRunning(pod, SignInPod.COURIER) && isWaiting(pod, SignInPod.SIGN_IN);
            case WAITING_FOR_CODE -> hasStarted(pod, SignInPod.SIGN_IN);
        };
    }

    /** Running now, or ran already: the command has been reached. */
    static boolean hasStarted(Pod pod, String container) {
        Optional<ContainerState> state = stateOf(pod, container);
        return state.map(s -> s.getRunning() != null || s.getTerminated() != null).orElse(false);
    }

    private static boolean isRunning(Pod pod, String container) {
        return stateOf(pod, container).map(s -> s.getRunning() != null).orElse(false);
    }

    private static boolean isWaiting(Pod pod, String container) {
        return stateOf(pod, container).map(s -> s.getWaiting() != null).orElse(false);
    }

    private static boolean isPlaced(Pod pod) {
        String node = pod.getSpec() == null ? null : pod.getSpec().getNodeName();
        return node != null && !node.isBlank();
    }

    private static Optional<ContainerState> stateOf(Pod pod, String container) {
        for (ContainerStatus status : UnitStartFailure.statuses(pod)) {
            if (container.equals(status.getName())) {
                return Optional.ofNullable(status.getState());
            }
        }
        return Optional.empty();
    }
}
