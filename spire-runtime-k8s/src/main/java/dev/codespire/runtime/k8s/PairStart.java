package dev.codespire.runtime.k8s;

import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.util.List;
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

    /** Whatever it throws, pods may be left: its caller removes the unit. */
    void start(UnitContext unit) {
        NodeSearch search = new NodeSearch(config.unitStartTimeout());
        StartTime time = new StartTime(config);
        createProxySide(unit, search.full());
        while (true) {
            try {
                startPair(unit, search, time);
                return;
            } catch (NodeFullException full) {
                move(unit, search, full);
            }
        }
    }

    /** The old pods are gone by now. A cancel that ran meanwhile found none to stop, so the mark is read on both sides. */
    private void move(UnitContext unit, NodeSearch search, NodeFullException full) {
        if (search.leave()) {
            LOG.info("run {}: the node {} does not take the pod {}, so the unit's pods are made again on another node "
                    + "(move {} of {}). The scheduler says: {}", unit.runId(), search.full().getLast(), full.pod(),
                    search.full().size(), NodeSearch.MAX_MOVES, full.getMessage());
        } else {
            LOG.info("run {}: no other node with room was found for the pod {}, so the unit's pods go back to any node "
                    + "and wait there. The scheduler says: {}", unit.runId(), full.pod(), full.getMessage());
        }
        failIfCancelled(unit.runId());
        createProxySide(unit, search.full());
        failIfCancelled(unit.runId());
    }

    private void startPair(UnitContext unit, NodeSearch search, StartTime time) {
        String runId = unit.runId();
        Pod proxy = placed(runId, time, () -> start.awaitProxy(runId, time.forProxies(search.roomForTheProxy())));
        search.at(proxy.getSpec().getNodeName());
        Pod web = unit.spec().web() == null ? null : placed(runId, time,
                () -> start.awaitWeb(runId, time.forProxies(search.roomBesideIt(time.proxiesEnd()))));
        failIfCancelled(runId);
        createUnitPod(unit, proxy, web);
        placed(runId, time, () -> start.awaitAgent(runId, time.forTheAgent(search.roomBesideIt(time.end()))));
        // A cancel that marked the anchor while the agent started finds no unit pod to stop if this returned.
        failIfCancelled(runId);
    }

    /** What {@code wait} found. A pod that got its node just before its removal is waited for again; nothing was removed. */
    private Pod placed(String runId, StartTime time, Supplier<Pod> wait) {
        while (true) {
            try {
                return wait.get();
            } catch (NodeFullException full) {
                if (removal.removed(runId, full.pod(), time.end())) {
                    throw full;
                }
            }
        }
    }

    private void createProxySide(UnitContext unit, List<String> fullNodes) {
        Pod proxy = NodePlacement.awayFrom(proxyPod(unit), fullNodes);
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

    private void createUnitPod(UnitContext unit, Pod proxy, Pod web) {
        Pod unitPod = UnitPod.of(unit, proxy.getStatus().getPodIP(), handoff);
        client.pods().inNamespace(config.namespace())
                .resource(web == null ? unitPod : UnitPod.withWebProxy(unitPod, web.getStatus().getPodIP())).create();
    }

    private void failIfCancelled(String runId) {
        if (teardown.isCancelled(runId)) {
            throw UnitNotStartedException.runtime(UnitCreate.CANCELLED_BEFORE_START);
        }
    }
}
