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

    /** One create: its unit, the nodes it has tried and its time. */
    private record Attempt(UnitContext unit, NodeSearch search, StartTime time) {

        String runId() {
            return unit.runId();
        }
    }

    /** The pods that a unit pod calls. {@code web} is null for a unit without internet. */
    private record Proxies(Pod proxy, Pod web) {
    }

    /** Whatever it throws, pods may be left: its caller removes the unit. */
    void start(UnitContext unit) {
        Attempt attempt = new Attempt(unit, new NodeSearch(config.unitStartTimeout()), new StartTime(config));
        createProxySide(attempt);
        while (true) {
            try {
                startPair(attempt);
                return;
            } catch (NodeFullException full) {
                move(attempt, full);
            }
        }
    }

    /** The old pods are gone by now. A cancel that ran meanwhile found none to stop, so the mark is read on both sides. */
    private void move(Attempt attempt, NodeFullException full) {
        NodeSearch search = attempt.search();
        if (search.leave()) {
            LOG.info("run {}: the node {} does not take the pod {}, so the unit's pods are made again on another node "
                    + "(move {} of {}). The scheduler says: {}", attempt.runId(), search.full().getLast(), full.pod(),
                    search.full().size(), NodeSearch.MAX_MOVES, full.getMessage());
        } else {
            LOG.info("run {}: no other node with room was found for the pod {}, so the unit's pods go back to any node "
                    + "and wait there. The scheduler says: {}", attempt.runId(), full.pod(), full.getMessage());
        }
        failIfCancelled(attempt.runId());
        createProxySide(attempt);
        failIfCancelled(attempt.runId());
    }

    private void startPair(Attempt attempt) {
        String runId = attempt.runId();
        NodeSearch search = attempt.search();
        StartTime time = attempt.time();
        Pod proxy = placedProxy(attempt,
                () -> start.awaitProxy(runId, time.forProxies(search.roomForTheProxy(time.proxiesEnd()))));
        search.at(proxy.getSpec().getNodeName());
        Pod web = attempt.unit().spec().web() == null ? null : placedProxy(attempt,
                () -> start.awaitWeb(runId, time.forProxies(search.roomBesideIt(time.provisionalEnd()))));
        failIfCancelled(runId);
        startUnitPod(attempt, new Proxies(proxy, web));
        // A cancel that marked the anchor while the agent started finds no unit pod to stop if this returned.
        failIfCancelled(runId);
    }

    private void startUnitPod(Attempt attempt, Proxies proxies) {
        String runId = attempt.runId();
        NodeSearch search = attempt.search();
        StartTime time = attempt.time();
        Supplier<Pod> agent = () -> start.awaitAgent(runId, time.forTheAgent(search.roomBesideIt(time.end())));
        createUnitPod(attempt.unit(), proxies);
        while (placed(attempt, agent).isEmpty()) {
            LOG.info("run {}: the disk of the pod {} got a node while that pod was removed, so the pod is made again beside "
                    + "the same proxies", runId, UnitNames.unitPod(runId));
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
     * The time of the first proxies ends only with a removal that took place, and then at its start.
     *
     * @throws NodeFullException {@code full}, when every pod was removed
     */
    private boolean isUnitPodAloneRemoved(Attempt attempt, NodeFullException full) {
        long end = attempt.time().provisionalEnd();
        PairRemoval.Removed removed = removal.removed(attempt.runId(), full, end);
        if (removed == PairRemoval.Removed.ALL_PODS) {
            attempt.time().begin(end);
            throw full;
        }
        return removed == PairRemoval.Removed.THE_UNIT_POD;
    }

    private void createProxySide(Attempt attempt) {
        UnitContext unit = attempt.unit();
        Pod proxy = NodePlacement.awayFrom(proxyPod(unit), attempt.search().full());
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
