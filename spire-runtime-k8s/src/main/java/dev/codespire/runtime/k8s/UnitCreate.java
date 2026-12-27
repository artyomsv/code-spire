package dev.codespire.runtime.k8s;

import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.OwnerReference;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.api.model.Secret;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;

/**
 * Creates a unit's objects, in the one order that is safe: the anchor, the claim of a unit that writes to one, the
 * Secrets, the policies, the proxy pod (and the web pod), and only once their proxies listen the unit pod, which needs
 * their IPs. It returns once the agent runs. Whatever fails, nothing of the unit stays ({@link #removeAfterFailedCreate}).
 */
final class UnitCreate {
    static final String CANCELLED_BEFORE_START = "the run was cancelled before its unit pod was created";
    private final KubernetesClient client;
    private final KubernetesRuntimeConfig config;
    private final HandoffStore handoff;
    private final UnitAnchor anchors;
    private final UnitStart start;
    private final UnitTeardown teardown;

    UnitCreate(KubernetesClient client, KubernetesRuntimeConfig config, HandoffStore handoff) {
        this.client = client;
        this.config = config;
        this.handoff = handoff;
        this.anchors = new UnitAnchor(client, config.namespace());
        this.start = new UnitStart(client, config);
        this.teardown = new UnitTeardown(client, config.namespace());
    }

    /** @param hold the binding of a held build, or null for every other unit */
    OwnerReference create(RunUnitSpec spec, PublicationKey hold) {
        String runId = spec.runId();
        OwnerReference anchor;
        try {
            anchor = anchors.create(spec, hold);
        } catch (KubernetesClientException refused) {
            throw apiFailure("could not create the anchor of run " + runId, refused);
        }
        try {
            createObjects(spec, anchor);
            startUnit(spec, anchor);
            teardown.dropFetchSecret(spec);
        } catch (RuntimeException thrown) {
            RuntimeException failed = thrown instanceof KubernetesClientException refused
                    ? apiFailure("could not create the unit of run " + runId, refused) : thrown;
            removeAfterFailedCreate(runId, failed);
            throw failed;
        }
        return anchor;
    }

    /**
     * A refusal reaches the run row and the worker's log by code and reason only ({@link ApiServerFault}): fabric8's own
     * exception, with the server's URL and the raw Status, is not attached.
     */
    private static UnitNotStartedException apiFailure(String headline, KubernetesClientException refused) {
        return UnitNotStartedException.runtime(headline + ": " + ApiServerFault.describe(refused));
    }

    /**
     * Whatever failed, a pod left behind may still start a paid agent, or hold the model credential, with nobody
     * attached to stop it, and a Secret left behind holds a credential. So nothing stays (M5-AC-14), the anchor and the
     * claim of a held build included: nothing was built. Unless a delete was refused: then the anchor stays, and the unit
     * is discoverable. An interrupted create still deletes: fabric8's blocking calls fail at once on an interrupted
     * thread, so the flag is cleared for the deletes and set again after them.
     */
    private void removeAfterFailedCreate(String runId, RuntimeException failed) {
        boolean interrupted = Thread.interrupted();
        try {
            teardown.removeAfterFailedCreate(runId, failed);
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void createObjects(RunUnitSpec spec, OwnerReference anchor) {
        String runId = spec.runId();
        if (UnitRefusals.isHeld(spec)) {
            handoff.createHeld(runId, anchor);
        } else if (UnitRefusals.writesToTheClaim(spec)) {
            handoff.create(runId, anchor);
        }
        for (Secret secret : UnitSecrets.of(spec, config, anchor)) {
            client.secrets().inNamespace(config.namespace()).resource(secret).create();
        }
        client.network().v1().networkPolicies().inNamespace(config.namespace())
                .resource(UnitPolicies.unit(runId, config, anchor)).create();
        client.network().v1().networkPolicies().inNamespace(config.namespace())
                .resource(UnitPolicies.proxy(runId, config, anchor)).create();
        client.pods().inNamespace(config.namespace()).resource(proxyPod(spec, anchor)).create();
        if (spec.web() != null) {
            createWebSide(new UnitContext(spec, config, anchor));
        }
    }

    /** A unit that starts from a checkpoint has its proxy pod where that claim is ({@link CheckpointClaim}). */
    private Pod proxyPod(RunUnitSpec spec, OwnerReference anchor) {
        Pod proxy = ProxyPod.of(spec, config, anchor);
        return CheckpointClaim.of(spec)
                .map(start -> CheckpointClaim.onTheProxyPod(proxy, handoff.reader(start.run(), CheckpointClaim.VOLUME)))
                .orElse(proxy);
    }

    private void createWebSide(UnitContext unit) {
        for (NetworkPolicy policy : UnitPolicies.web(unit)) {
            client.network().v1().networkPolicies().inNamespace(config.namespace()).resource(policy).create();
        }
        client.pods().inNamespace(config.namespace()).resource(WebPod.of(unit)).create();
    }

    private void startUnit(RunUnitSpec spec, OwnerReference anchor) {
        String runId = spec.runId();
        UnitStart.ProxyAddresses proxies = start.awaitProxies(spec);
        if (teardown.isCancelled(runId)) {
            throw UnitNotStartedException.runtime(CANCELLED_BEFORE_START);
        }
        Pod unitPod = UnitPod.of(new UnitContext(spec, config, anchor), proxies.proxy(), handoff);
        client.pods().inNamespace(config.namespace())
                .resource(proxies.web() == null ? unitPod : UnitPod.withWebProxy(unitPod, proxies.web())).create();
        start.awaitAgent(runId);
        // A cancel that marked the anchor while the agent started finds no unit pod to stop if this returned.
        if (teardown.isCancelled(runId)) {
            throw UnitNotStartedException.runtime(CANCELLED_BEFORE_START);
        }
    }
}
