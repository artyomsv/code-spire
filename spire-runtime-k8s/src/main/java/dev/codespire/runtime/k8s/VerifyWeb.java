package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Starts the web proxy pod of a verify attempt whose checks may open hosts
 * (docs/superpowers/specs/2026-12-18-factory-on-kubernetes-step-5b-design.md). It is made after the prepare pod and its
 * credential are gone, and before the checks pod: its configuration, then its policy, then the pod. The checks pod is
 * made only once this pod listens, because a check's first download would otherwise fail on a race.
 */
final class VerifyWeb {

    private static final Logger LOG = LoggerFactory.getLogger(VerifyWeb.class);

    /** @param ip the pod's address when it listens, else null; {@code end} then says why not */
    record Started(String ip, VerifyWait.End end) {
    }

    private final KubernetesClient client;
    private final VerifyWait waits;

    VerifyWeb(KubernetesClient client, VerifyWait waits) {
        this.client = client;
        this.waits = waits;
    }

    /** @throws RuntimeCallFailedException when the API server refuses one of the three objects */
    Started start(VerifyUnit unit, VerifyWait.Bounds bounds) {
        String namespace = unit.namespace();
        try {
            client.secrets().inNamespace(namespace).resource(VerifyPods.webSecret(unit)).create();
            client.network().v1().networkPolicies().inNamespace(namespace).resource(VerifyPolicies.web(unit)).create();
            client.pods().inNamespace(namespace).resource(VerifyPods.web(unit, bounds.secondsLeft())).create();
        } catch (KubernetesClientException notMade) {
            throw ApiServerFault.failed("the web proxy pod of run " + unit.runId() + " could not be created", notMade);
        }
        VerifyWait.Awaited awaited =
                waits.awaitListening(new VerifyWait.Target(unit.webPod(), WebPod.WEB_PROXY), bounds);
        if (awaited.end() != VerifyWait.End.LISTENING) {
            LOG.warn("the web proxy of the verify of run {} did not start: {} {}", unit.runId(), awaited.end(),
                    awaited.detail());
            return new Started(null, awaited.end());
        }
        return new Started(awaited.pod().getStatus().getPodIP(), awaited.end());
    }
}
