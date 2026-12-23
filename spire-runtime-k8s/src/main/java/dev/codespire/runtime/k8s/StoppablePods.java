package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.Pod;
import java.util.List;

/** The pods of a unit that a cancel stops. A verify's pods are not among them: their own removal ends those. */
final class StoppablePods {
    private StoppablePods() {
    }

    /** The proxy pod first: it holds the model credential. */
    static List<String> names(String runId) {
        return List.of(UnitNames.proxyPod(runId), UnitNames.webPod(runId), UnitNames.unitPod(runId),
                UnitNames.gatePod(runId), UnitNames.publisherPod(runId));
    }

    /** Whether a cancel would find one at work. A pod that has ended, or that is already being deleted, is not. */
    static boolean isOneAtWork(List<Pod> pods, UnitOfRun unit) {
        return pods.stream().anyMatch(pod -> isStopped(unit, pod.getMetadata().getName())
                && pod.getMetadata().getDeletionTimestamp() == null && !UnitOutcome.hasEnded(pod));
    }

    private static boolean isStopped(UnitOfRun unit, String pod) {
        boolean isSpared = unit.permitted() && pod.equals(UnitNames.publisherPod(unit.runId()));
        return !isSpared && names(unit.runId()).contains(pod);
    }

    /** @param permitted whether its anchor carries a permit: a cancel then leaves the publisher pod ({@link PermitSparing}) */
    record UnitOfRun(String runId, boolean permitted) {
    }
}
