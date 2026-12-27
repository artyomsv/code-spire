package dev.codespire.runtime.k8s;

import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.util.Optional;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Makes a unit's pods and waits until its agent runs. The unit pod must be on its proxy pod's node, so a node that has room
 * for the proxy pod alone is the wrong one. Then every pod is removed and made again on another node ({@link NodeSearch}).
 * Nothing of the unit has run by then but its proxies, so nothing is lost.
 *
 * <p>The other objects of the unit stay, so the new pods stand under the same policies and pass the same seals. The web pod
 * moves too: the agent speaks plain HTTP to it, as it does to the proxy pod.
 */
final class PairStart {

    private static final Logger LOG = LoggerFactory.getLogger(PairStart.class);

    private final KubernetesClient client;
    private final KubernetesRuntimeConfig config;
    private final HandoffStore handoff;
    private final UnitStart start;
    private final UnitTeardown teardown;
    private final PairRemoval removal;

    PairStart(KubernetesClient client, KubernetesRuntimeConfig config, HandoffStore handoff) {
        this.client = client;
        this.config = config;
        this.handoff = handoff;
        this.start = new UnitStart(client, config);
        this.teardown = new UnitTeardown(client, config.namespace());
        this.removal = new PairRemoval(client, config.namespace(), handoff);
    }

    /**
     * One create: its unit, the nodes it has tried and its time.
     *
     * @param proxyImages one wait for the images of every proxy pod, or each web pod without room would start it again
     */
    private record Attempt(UnitContext unit, NodeSearch search, StartTime time, ImagePullWait proxyImages) {

        String runId() {
            return unit.runId();
        }
    }

    /** The pods that a unit pod calls. {@code web} is null for a unit without internet. */
    private record Proxies(Pod proxy, Pod web) {
    }

    /** Whatever it throws, pods may be left: its caller removes the unit. */
    void start(UnitContext unit) {
        NodeSearch search = new NodeSearch(config.unitStartTimeout());
        createProxySide(unit, search);
        Attempt attempt = new Attempt(unit, search, new StartTime(config),
                new ImagePullWait(config.unitStartTimeout()));
        while (true) {
            try {
                startPair(attempt);
                return;
            } catch (NodeFullException full) {
                createAgain(attempt);
            }
        }
    }

    /** The old pods are gone by now. A cancel that ran meanwhile found none to stop, so the mark is read on both sides. */
    private void createAgain(Attempt attempt) {
        failIfCancelled(attempt.runId());
        createProxySide(attempt.unit(), attempt.search());
        failIfCancelled(attempt.runId());
    }

    /** @param diskNode the node of the unit's disk, or null when it has none */
    private static void leave(Attempt attempt, NodeFullException full, String diskNode) {
        String runId = attempt.runId();
        String left = attempt.search().node();
        switch (attempt.search().leave(diskNode, attempt.time().end())) {
            case ANOTHER_NODE -> LOG.info("run {}: the node {} does not take the pod {}, so the unit's pods are made again "
                    + "on another node. The scheduler says: {}", runId, left, full.pod(), full.getMessage());
            case THE_NODE_OF_THE_DISK -> LOG.info("run {}: the unit's disk is on the node {}, so the unit's pods are made "
                    + "again there. The scheduler says about {}: {}", runId, diskNode, full.pod(), full.getMessage());
            case ANY_NODE -> LOG.info("run {}: the pod {} got no node, so the unit's pods are made again and may go to "
                    + "any node. The scheduler says: {}", runId, full.pod(), full.getMessage());
        }
    }

    private void startPair(Attempt attempt) {
        String runId = attempt.runId();
        NodeSearch search = attempt.search();
        StartTime time = attempt.time();
        Pod proxy = placedProxy(attempt, () -> start.awaitProxy(runId,
                time.forProxies(search.roomForTheProxy(time::proxiesEnd)).with(attempt.proxyImages())
                        .doing(pod -> watchTheWebPod(attempt, pod))));
        search.at(proxy.getSpec().getNodeName());
        Pod web = attempt.unit().spec().web() == null ? null : placedProxy(attempt,
                () -> start.awaitWeb(runId, time.forProxies(search.roomForTheWebPod(time::provisionalEnd))));
        failIfCancelled(runId);
        startUnitPod(attempt, new Proxies(proxy, web));
        // A cancel that marked the anchor while the agent started finds no unit pod to stop if this returned.
        failIfCancelled(runId);
    }

    /**
     * A web pod that has no room beside a proxy pod that starts slowly: its time counts from the moment that pod has a node.
     * The two pods are looked at in turn, so the API server is not asked more often than for one.
     */
    private void watchTheWebPod(Attempt attempt, Pod proxy) {
        String node = proxy.getSpec().getNodeName();
        if (attempt.unit().spec().web() == null || node == null) {
            return;
        }
        attempt.search().at(node);
        Pod web = start.present(UnitNames.webPod(attempt.runId()));
        UnitStart.failIfWithoutANode(web, attempt.search().roomForTheWebPod(attempt.time()::provisionalEnd));
        UnitStart.pause(web.getMetadata().getName());
    }

    private void startUnitPod(Attempt attempt, Proxies proxies) {
        String runId = attempt.runId();
        NodeSearch search = attempt.search();
        StartTime time = attempt.time();
        Supplier<Pod> agent = () -> start.awaitAgent(runId, time.forTheAgent(search.roomBesideIt(time::end)));
        createUnitPod(attempt.unit(), proxies);
        while (placed(attempt, agent).isEmpty()) {
            LOG.info("run {}: the pod {} is made again beside the same proxies, because its unit gains nothing by "
                    + "leaving their node", runId, UnitNames.unitPod(runId));
            failIfCancelled(runId);
            createUnitPod(attempt.unit(), proxies);
            failIfCancelled(runId);
        }
    }

    private Pod placedProxy(Attempt attempt, Supplier<Pod> wait) {
        return placed(attempt, wait).orElseThrow(() -> new IllegalStateException(
                "the unit pod of run " + attempt.runId() + " was removed before it was made"));
    }

    /**
     * What {@code wait} found, or empty when the unit pod alone was removed. A pod that got its node just before its
     * removal is waited for again; nothing was removed.
     */
    private Optional<Pod> placed(Attempt attempt, Supplier<Pod> wait) {
        while (true) {
            try {
                return Optional.of(wait.get());
            } catch (NodeFullException full) {
                if (isUnitPodAloneRemoved(attempt, full)) {
                    return Optional.empty();
                }
            }
        }
    }

    /**
     * Removes what must go. The time of the first proxies ends only with a removal that took place, and then at its start.
     *
     * @throws NodeFullException {@code full}, when every pod was removed
     */
    private boolean isUnitPodAloneRemoved(Attempt attempt, NodeFullException full) {
        long end = attempt.time().provisionalEnd();
        PairRemoval.Removed removed =
                removal.removed(new PairRemoval.Request(attempt.runId(), full, attempt.search(), end));
        if (removed.part() == PairRemoval.Part.ALL_PODS) {
            attempt.time().begin(end);
            leave(attempt, full, removed.diskNode());
            throw full;
        }
        return removed.part() == PairRemoval.Part.THE_UNIT_POD;
    }

    private void createProxySide(UnitContext unit, NodeSearch search) {
        Pod proxy = search.placed(proxyPod(unit));
        client.pods().inNamespace(config.namespace()).resource(proxy).create();
        if (unit.spec().web() != null) {
            client.pods().inNamespace(config.namespace()).resource(WebPod.of(unit)).create();
        }
    }

    /** A unit that starts from a checkpoint has its proxy pod where that claim is ({@link CheckpointClaim}). */
    private Pod proxyPod(UnitContext unit) {
        Pod proxy = ProxyPod.of(unit.spec(), config, unit.anchor());
        return CheckpointClaim.of(unit.spec())
                .map(from -> CheckpointClaim.onTheProxyPod(proxy, handoff.reader(from.run(), CheckpointClaim.VOLUME)))
                .orElse(proxy);
    }

    private void createUnitPod(UnitContext unit, Proxies proxies) {
        Pod web = proxies.web();
        Pod unitPod = UnitPod.of(unit, proxies.proxy().getStatus().getPodIP(), handoff);
        client.pods().inNamespace(config.namespace())
                .resource(web == null ? unitPod : UnitPod.withWebProxy(unitPod, web.getStatus().getPodIP())).create();
    }

    private void failIfCancelled(String runId) {
        if (teardown.isCancelled(runId)) {
            throw UnitNotStartedException.runtime(UnitCreate.CANCELLED_BEFORE_START);
        }
    }
}
