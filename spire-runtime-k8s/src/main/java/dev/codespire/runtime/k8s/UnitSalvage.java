package dev.codespire.runtime.k8s;

import dev.codespire.runtime.Finalization;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.time.Duration;

/**
 * Waits for a unit pod to end and reads how it ended. The worker calls salvage as soon as the agent runs, so the
 * wait is the pod's own deadline ({@code activeDeadlineSeconds}: the wall clock plus the init timeout, the start
 * timeout and the seal deadline, set by this arm) plus the drain window for its grace. A failed read is retried until
 * that deadline: one blip of the API server must not end a paid review that is still running. Deletes nothing.
 */
final class UnitSalvage {

    /** The unit pod's grace, and a margin for the last log read. */
    static final Duration DRAIN_WINDOW = Duration.ofSeconds(60);

    static final Duration POLL = Duration.ofSeconds(2);

    static final String STOPPED_WITH_NO_WORKER = "the agent was still running with no worker and was stopped";

    private final KubernetesClient client;

    private final KubernetesRuntimeConfig config;

    private final Duration drainWindow;

    UnitSalvage(KubernetesClient client, KubernetesRuntimeConfig config, Duration drainWindow) {
        this.client = client;
        this.config = config;
        this.drainWindow = drainWindow;
    }

    /** The pod's deadline plus the drain window; before the pod was read, the init timeout stands in for it. */
    Duration waitFor(Pod pod) {
        Long deadline = pod == null || pod.getSpec() == null ? null : pod.getSpec().getActiveDeadlineSeconds();
        Duration podDeadline = deadline == null ? config.initTimeout() : Duration.ofSeconds(deadline);
        return podDeadline.plus(drainWindow);
    }

    Finalization salvage(String runId) {
        String name = UnitNames.unitPod(runId);
        long started = System.nanoTime();
        Duration limit = waitFor(null);
        KubernetesClientException lastError = null;
        String disruption = null;
        while (true) {
            try {
                Pod pod = client.pods().inNamespace(config.namespace()).withName(name).get();
                if (pod == null) {
                    return gone(runId, disruption);
                }
                disruption = PodDisruption.reasonOf(pod).orElse(null);
                if (UnitOutcome.hasEnded(pod)) {
                    return UnitOutcome.of(pod, proxyPodOf(runId));
                }
                limit = waitFor(pod);
                lastError = null;
            } catch (KubernetesClientException unreadable) {
                lastError = unreadable;
            }
            if (System.nanoTime() - started > limit.toNanos()) {
                return timedOut(name, limit, lastError);
            }
            if (!pause()) {
                return Finalization.faulted("interrupted while waiting for the unit pod " + name
                        + " to end; it is left running for inspection");
            }
        }
    }

    /**
     * One read, for a unit whose worker is gone: {@code stop} ends an agent that still runs, with its pods, so nothing
     * of it is left to observe. A pod that cannot be read is left as it is, since it may belong to a live worker's unit
     * whose state nobody knows.
     */
    Finalization salvageAbandoned(String runId, Runnable stop) {
        String name = UnitNames.unitPod(runId);
        Pod pod;
        try {
            pod = client.pods().inNamespace(config.namespace()).withName(name).get();
        } catch (KubernetesClientException unreadable) {
            return Finalization.faulted("the unit pod " + name + " could not be read: "
                    + ApiServerFault.describe(unreadable));
        }
        if (pod == null) {
            return gone(runId, null);
        }
        if (UnitOutcome.hasEnded(pod)) {
            return UnitOutcome.of(pod, proxyPodOf(runId));
        }
        stop.run();
        return Finalization.vanished(STOPPED_WITH_NO_WORKER);
    }

    /** An evicted pod is deleted soon after, so what the last read said is the only word on why. */
    private static Finalization gone(String runId, String disruptionOrNull) {
        return Finalization.vanished("no unit pod of run " + runId + " remains"
                + (disruptionOrNull == null ? "" : "; its last known state was " + disruptionOrNull));
    }

    /** Names the API server's answer by code and reason only: its raw message carries the server's URL and path. */
    private static Finalization timedOut(String name, Duration limit, KubernetesClientException lastErrorOrNull) {
        if (lastErrorOrNull != null) {
            return Finalization.faulted("the unit pod " + name + " could not be read until " + limit
                    + " had passed: " + ApiServerFault.describe(lastErrorOrNull));
        }
        return Finalization.faulted("the unit pod " + name + " did not end within " + limit
                + "; it is left running for inspection");
    }

    /** Best effort: the proxy pod only adds a note to the outcome. */
    private Pod proxyPodOf(String runId) {
        try {
            return client.pods().inNamespace(config.namespace()).withName(UnitNames.proxyPod(runId)).get();
        } catch (KubernetesClientException unreadable) {
            return null;
        }
    }

    /** @return false when interrupted, with the flag set again */
    private static boolean pause() {
        try {
            Thread.sleep(POLL);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
