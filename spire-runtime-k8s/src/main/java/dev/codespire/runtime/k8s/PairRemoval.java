package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.net.HttpURLConnection;
import java.time.Duration;
import java.util.List;
import java.util.function.Supplier;

/**
 * Removes a unit's pods so that they can be made again under the same names on another node. The anchor, the Secrets, the
 * policies and the claim stay. It returns only when no pod is left: a new unit pod must never get the address of the old
 * proxy pod.
 */
final class PairRemoval {

    static final Duration GONE_WAIT = Duration.ofSeconds(60);

    private final KubernetesClient client;
    private final String namespace;
    private final HandoffStore handoff;

    PairRemoval(KubernetesClient client, String namespace, HandoffStore handoff) {
        this.client = client;
        this.namespace = namespace;
        this.handoff = handoff;
    }

    /**
     * @param unplaced the pod that has no node
     * @param end      when the create gives up
     * @return false when that pod got a node in the meantime, or is about to. Then nothing was removed.
     */
    boolean removed(String runId, String unplaced, long end) {
        long deadline = Math.min(end, System.nanoTime() + GONE_WAIT.toNanos());
        if (!removedWithoutANode(runId, unplaced, deadline)) {
            return false;
        }
        List<String> pods = List.of(UnitNames.unitPod(runId), UnitNames.webPod(runId), UnitNames.proxyPod(runId));
        for (String pod : pods) {
            within(deadline, "could not delete the pod " + pod, () -> client.pods().inNamespace(namespace).withName(pod)
                    .withGracePeriod(UnitTeardown.STOP_GRACE.toSeconds()).delete());
        }
        for (String pod : pods) {
            awaitGone(pod, deadline);
        }
        return true;
    }

    private boolean removedWithoutANode(String runId, String name, long deadline) {
        while (true) {
            Pod pod = read(name, deadline);
            if (pod == null) {
                return true;
            }
            if (FullNodeWait.unplaced(pod).isEmpty() || isItsDiskPlaced(runId, name, deadline)) {
                return false;
            }
            if (within(deadline, "could not delete the pod " + name, () -> isDeletedAsRead(pod))) {
                return true;
            }
            failWhenOver(name, deadline);
            UnitStart.pause(name);
        }
    }

    /**
     * The scheduler chooses a node for the claim first and writes the pod's node only when the disk is there. A unit that
     * moved in between could start on no other node. Only the unit pod mounts the claim, so no other pod waits for it.
     */
    private boolean isItsDiskPlaced(String runId, String name, long deadline) {
        return UnitNames.unitPod(runId).equals(name) && within(deadline,
                "could not list the claim of run " + runId + " while the unit moved", () -> handoff.hasANode(runId));
    }

    /** The delete names the version that was read, so the API server refuses it when the scheduler was faster. */
    private boolean isDeletedAsRead(Pod pod) {
        try {
            client.pods().inNamespace(namespace).withName(pod.getMetadata().getName())
                    .lockResourceVersion(pod.getMetadata().getResourceVersion()).delete();
            return true;
        } catch (KubernetesClientException refused) {
            if (refused.getCode() == HttpURLConnection.HTTP_CONFLICT) {
                return false;
            }
            throw refused;
        }
    }

    private void awaitGone(String name, long deadline) {
        while (read(name, deadline) != null) {
            failWhenOver(name, deadline);
            UnitStart.pause(name);
        }
    }

    private static void failWhenOver(String name, long deadline) {
        if (System.nanoTime() > deadline) {
            throw UnitNotStartedException.runtime("the pod " + name
                    + " could not be removed in time, so the unit could not move to a node with room");
        }
    }

    private Pod read(String name, long deadline) {
        return within(deadline, "could not read the pod " + name + " while the unit moved",
                () -> client.pods().inNamespace(namespace).withName(name).get());
    }

    private static <T> T within(long deadline, String what, Supplier<T> call) {
        try {
            return TransientReads.within(call, deadline, what);
        } catch (RuntimeCallFailedException refused) {
            throw UnitNotStartedException.runtime(refused.getMessage());
        }
    }
}
