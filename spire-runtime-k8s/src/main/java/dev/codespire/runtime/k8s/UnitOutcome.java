package dev.codespire.runtime.k8s;

import dev.codespire.runtime.Finalization;
import io.fabric8.kubernetes.api.model.ContainerStateTerminated;
import io.fabric8.kubernetes.api.model.ContainerStatus;
import io.fabric8.kubernetes.api.model.Pod;
import java.util.Optional;

/**
 * How an ended unit pod maps to a {@link Finalization}, as on the Docker arm: the exit code is the agent's.
 *
 * <ul>
 *   <li>The pod passed its deadline: overran.</li>
 *   <li>The cluster took the pod away ({@link PodDisruption}) before the agent handed off: vanished, with the
 *       cluster's reason. The kill's exit code says nothing about the agent. In a disrupted pod the agent has handed
 *       off only when it exited 0 after DONE and the publisher exited 0 too: a publisher killed (137) may or may not
 *       have printed the answer, so the run worker decides by the answer it holds. An agent that failed on its own
 *       (a non-zero exit that is not a kill by signal) is not vanished: its exit decides, as below.</li>
 *   <li>The agent exited non-zero: salvaged with its code, whether or not it wrote DONE. A publisher stopped before
 *       DONE is said in the detail, and so is a cause such as {@code OOMKilled}.</li>
 *   <li>The agent exited 0 but never wrote DONE (the publisher exited 75): faulted, since nothing was handed off.</li>
 *   <li>The agent exited 0 otherwise: salvaged 0.</li>
 *   <li>No exit of the agent was seen: faulted.</li>
 * </ul>
 */
final class UnitOutcome {

    /** {@code spire-publish-none --stay-until-term}: TERM arrived before the agent wrote DONE. */
    static final int PUBLISHER_TERM_BEFORE_DONE = 75;

    /** An exit of 128 plus SIGKILL: the container was killed, so the code says nothing of how the agent ended. */
    static final int KILLED_BY_SIGKILL = 137;

    /** An exit of 128 plus SIGTERM: the container was stopped, so the code says nothing of how the agent ended. */
    static final int KILLED_BY_SIGTERM = 143;

    /** What a detail says of a pod the cluster took away, before the cluster's reason and a closing parenthesis. */
    static final String TAKEN_AWAY = "the cluster took the unit pod away (";

    static final String DEADLINE_EXCEEDED = "DeadlineExceeded";

    static final String PUBLISHER_STOPPED_BEFORE_DONE = "the publisher was stopped before the agent wrote DONE";

    static final String NO_DONE_NOTE = "; the publisher was stopped before DONE";

    static final String VOLUME_FULL_NOTE = "; the unit wrote past the size limit of its own volume and was evicted";

    /** The kubelet's reason for any non-zero exit; it says nothing the code does not. */
    private static final String GENERIC_REASON = "Error";

    private static final String PHASE_SUCCEEDED = "Succeeded";

    private static final String PHASE_FAILED = "Failed";

    private UnitOutcome() {
    }

    static boolean hasEnded(Pod pod) {
        String phase = phaseOf(pod);
        return PHASE_SUCCEEDED.equals(phase) || PHASE_FAILED.equals(phase);
    }

    /** @param proxyPod the unit's proxy pod, or null when it is gone */
    static Finalization of(Pod unitPod, Pod proxyPod) {
        String note = proxyNote(proxyPod) + (PodDisruption.overfilledItsVolume(unitPod) ? VOLUME_FULL_NOTE : "");
        if (DEADLINE_EXCEEDED.equals(unitPod.getStatus().getReason())) {
            return Finalization.overran("the unit pod passed its deadline of "
                    + unitPod.getSpec().getActiveDeadlineSeconds() + " s and was stopped" + note);
        }
        ContainerStateTerminated publisher = terminatedOf(unitPod, UnitPod.PUBLISHER);
        boolean noDone = publisher != null
                && Integer.valueOf(PUBLISHER_TERM_BEFORE_DONE).equals(publisher.getExitCode());
        ContainerStateTerminated agent = terminatedOf(unitPod, UnitPod.AGENT);
        Optional<String> disruption = PodDisruption.reasonOf(unitPod);
        // In a disrupted pod only a clean publisher exit proves the answer was printed; a killed one (137) proves nothing,
        // so the unit is vanished and the run worker decides by the answer it holds (artyomsv/code-spire#555).
        boolean handedOff = exitedZero(agent) && !noDone && (disruption.isEmpty() || exitedZero(publisher));
        if (!handedOff && disruption.isPresent() && !failedOnItsOwn(agent)) {
            return Finalization.vanished(takenAway(disruption.orElseThrow()) + note);
        }
        if (agent == null || agent.getExitCode() == null) {
            return Finalization.faulted("the unit pod ended in phase " + phaseOf(unitPod)
                    + " with no exit of its agent" + (noDone ? NO_DONE_NOTE : "") + note);
        }
        int code = agent.getExitCode();
        // The agent's own exit decides; the cluster's reason stays in the detail, since a drain can be why it failed.
        String cut = disruption.isPresent() && failedOnItsOwn(agent) ? "; " + takenAway(disruption.orElseThrow()) : "";
        if (code == 0 && noDone) {
            return Finalization.faulted(PUBLISHER_STOPPED_BEFORE_DONE + "; agent exited 0" + note);
        }
        return Finalization.salvaged(code, "agent exited " + code + reasonOf(agent) + (noDone ? NO_DONE_NOTE : "")
                + note + cut);
    }

    /**
     * The agent ended by itself with a failure: a non-zero exit that is not a kill by signal. Its own exit decides the
     * run, disrupted pod or not, as it does in a pod nobody disrupted; the entrypoint writes DONE on every exit, so an
     * answer printed after a failure is no proof that the run succeeded (artyomsv/code-spire#555).
     */
    private static boolean failedOnItsOwn(ContainerStateTerminated agent) {
        Integer code = agent == null ? null : agent.getExitCode();
        return code != null && code != 0 && code != KILLED_BY_SIGKILL && code != KILLED_BY_SIGTERM;
    }

    private static String takenAway(String reason) {
        return TAKEN_AWAY + reason + ")";
    }

    private static boolean exitedZero(ContainerStateTerminated container) {
        return container != null && Integer.valueOf(0).equals(container.getExitCode());
    }

    private static String reasonOf(ContainerStateTerminated agent) {
        String reason = agent.getReason();
        return reason == null || reason.isBlank() || GENERIC_REASON.equals(reason) ? "" : " (" + reason + ")";
    }

    /**
     * A proxy pod evicted or failed while the agent ran shows up in the agent as a model error. Naming it here sends
     * an operator to the node, not to the vendor.
     */
    private static String proxyNote(Pod proxyPod) {
        if (proxyPod == null || !PHASE_FAILED.equals(phaseOf(proxyPod))) {
            return "";
        }
        String reason = proxyPod.getStatus().getReason();
        return "; the proxy pod " + proxyPod.getMetadata().getName() + " failed ("
                + (reason == null ? "no reason given" : reason) + ")";
    }

    private static ContainerStateTerminated terminatedOf(Pod pod, String container) {
        for (ContainerStatus status : UnitStartFailure.statuses(pod)) {
            if (container.equals(status.getName())) {
                return status.getState() == null ? null : status.getState().getTerminated();
            }
        }
        return null;
    }

    private static String phaseOf(Pod pod) {
        return pod.getStatus() == null ? null : pod.getStatus().getPhase();
    }
}
