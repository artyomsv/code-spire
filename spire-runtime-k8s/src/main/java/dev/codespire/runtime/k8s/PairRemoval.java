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
    enum Part { NOTHING, THE_UNIT_POD, ALL_PODS }

    /** @param diskNode the node of the unit's disk after the removal, or null when it has none */
    record Removed(Part part, String diskNode) {

        private static final Removed NOTHING = new Removed(Part.NOTHING, null);
    }

    /**
     * What is asked for.
     *
     * @param full   the pod that has no node, and what the scheduler says
     * @param search where the unit is now
     * @param end    when the create gives up
     */
    record Request(String runId, NodeFullException full, NodeSearch search, long end) {
    }

    /** One removal, with its own end. */
    private record Removal(Request request, long deadline) {

        String runId() {
            return request.runId();
        }

        NodeFullException full() {
            return request.full();
        }

        boolean isForTheUnitPod() {
            return UnitNames.unitPod(runId()).equals(full().pod());
        }

        boolean staysHere(String diskNode) {
            return request.search().staysHere(diskNode, request.end());
        }
    }

    /**
     * Nothing is removed when the pod got a node in the meantime, or when its unit gains nothing by leaving. The unit pod
     * alone is, when that became so just before the delete, as when its disk got this node: a new unit pod must then start
     * beside the same proxies. Only the unit pod makes the scheduler choose a node for the disk, so only then the claim is
     * read again.
     *
     * <p>A disk on another node is a reason to leave: when it is tied to that node, or not made yet, the unit can never
     * start here. Network storage that is bound could be mounted here too, but the claim does not show that, so it is
     * followed as well.
     */
    Removed removed(Request request) {
        Removal removal = new Removal(request, deadline(System.nanoTime(), request.end()));
        Removed seen = withoutTheRefusedPod(removal);
        if (seen.part() == Part.NOTHING) {
            return seen;
        }
        awaitGone(removal.full().pod(), removal);
        if (removal.isForTheUnitPod()) {
            seen = new Removed(Part.ALL_PODS, diskNode(removal));
            if (removal.staysHere(seen.diskNode())) {
                return new Removed(Part.THE_UNIT_POD, seen.diskNode());
            }
        }
        removeEveryPod(removal);
        return seen;
    }

    private void removeEveryPod(Removal removal) {
        String runId = removal.runId();
        List<String> pods = List.of(UnitNames.unitPod(runId), UnitNames.webPod(runId), UnitNames.proxyPod(runId));
        for (String pod : pods) {
            within(removal.deadline(), "could not delete the pod " + pod, () -> client.pods().inNamespace(namespace)
                    .withName(pod).withGracePeriod(UnitTeardown.STOP_GRACE.toSeconds()).delete());
        }
        for (String pod : pods) {
            awaitGone(pod, removal);
        }
    }

    static long deadline(long now, long end) {
        return Math.min(end, now + GONE_WAIT.toNanos());
    }

    /** Deletes the refused pod, unless it got a node or its unit stays. The answer has what the claim said just before. */
    private Removed withoutTheRefusedPod(Removal removal) {
        String name = removal.full().pod();
        while (true) {
            Pod pod = read(name, removal.deadline());
            if (pod != null && FullNodeWait.unplaced(pod).isEmpty()) {
                return Removed.NOTHING;
            }
            String diskNode = diskNode(removal);
            if (pod != null && removal.staysHere(diskNode)) {
                return Removed.NOTHING;
            }
            if (pod == null
                    || within(removal.deadline(), "could not delete the pod " + name, () -> isDeletedAsRead(pod))) {
                return new Removed(Part.ALL_PODS, diskNode);
            }
            failWhenOver(name, removal);
            UnitStart.pause(name);
        }
    }

    /**
     * The scheduler chooses a node for the claim first and writes the pod's node only when the disk is there. A unit that
     * moved in between could start on no other node. The pod's version does not change with the claim, so this is asked
     * before the pod is deleted and again after it. A choice that is written still later is found when the next pair is
     * refused.
     */
    private String diskNode(Removal removal) {
        String runId = removal.runId();
        return within(removal.deadline(), "could not list the claim of run " + runId + " while the unit moved",
                () -> handoff.nodeOf(runId)).orElse(null);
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
