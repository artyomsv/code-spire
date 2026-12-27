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

    /** What a removal took away. */
    enum Removed { NOTHING, THE_UNIT_POD, ALL_PODS }

    /** One removal: the pod without a node is {@code full}'s. */
    private record Removal(String runId, NodeFullException full, long deadline) {
    }

    /**
     * Nothing is removed when the pod got a node in the meantime, or is about to. The unit pod alone is, when its disk got
     * a node just before the delete: a new unit pod must then start beside the same proxies.
     *
     * @param full the pod that has no node, and what the scheduler says
     * @param end  when the create gives up
     */
    Removed removed(String runId, NodeFullException full, long end) {
        Removal removal = new Removal(runId, full, deadline(System.nanoTime(), end));
        if (!isRemovedWithoutANode(removal)) {
            return Removed.NOTHING;
        }
        awaitGone(full.pod(), removal);
        if (isItsDiskPlaced(removal)) {
            return Removed.THE_UNIT_POD;
        }
        List<String> pods = List.of(UnitNames.unitPod(runId), UnitNames.webPod(runId), UnitNames.proxyPod(runId));
        for (String pod : pods) {
            within(removal.deadline(), "could not delete the pod " + pod, () -> client.pods().inNamespace(namespace)
                    .withName(pod).withGracePeriod(UnitTeardown.STOP_GRACE.toSeconds()).delete());
        }
        for (String pod : pods) {
            awaitGone(pod, removal);
        }
        return Removed.ALL_PODS;
    }

    static long deadline(long now, long end) {
        return Math.min(end, now + GONE_WAIT.toNanos());
    }

    private boolean isRemovedWithoutANode(Removal removal) {
        String name = removal.full().pod();
        while (true) {
            Pod pod = read(name, removal.deadline());
            if (pod == null) {
                return true;
            }
            if (FullNodeWait.unplaced(pod).isEmpty() || isItsDiskPlaced(removal)) {
                return false;
            }
            if (within(removal.deadline(), "could not delete the pod " + name, () -> isDeletedAsRead(pod))) {
                return true;
            }
            failWhenOver(name, removal);
            UnitStart.pause(name);
        }
    }

    /**
     * The scheduler chooses a node for the claim first and writes the pod's node only when the disk is there. A unit that
     * moved in between could start on no other node. The pod's version does not change with the claim, so this is asked
     * before the pod is deleted and again after it. Only the unit pod mounts the claim, so no other pod waits for it.
     */
    private boolean isItsDiskPlaced(Removal removal) {
        String runId = removal.runId();
        return UnitNames.unitPod(runId).equals(removal.full().pod()) && within(removal.deadline(),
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

    private void awaitGone(String name, Removal removal) {
        while (read(name, removal.deadline()) != null) {
            failWhenOver(name, removal);
            UnitStart.pause(name);
        }
    }

    private static void failWhenOver(String name, Removal removal) {
        if (System.nanoTime() > removal.deadline()) {
            throw UnitNotStartedException.runtime("the pod " + name
                    + " could not be removed in time, so the unit could not move to a node with room. The scheduler said"
                    + " about " + removal.full().pod() + ": " + removal.full().getMessage());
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
