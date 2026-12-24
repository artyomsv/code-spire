package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyList;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.dsl.NonNamespaceOperation;
import io.fabric8.kubernetes.client.dsl.Resource;
import java.net.HttpURLConnection;
import java.time.Duration;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The network policy of one late publisher pod ({@link LatePod}). A policy with its name may be there already, and what
 * then happens depends on the publisher:
 * <ul>
 *   <li>a run's push happens once, so a policy that is there is a fault;
 *   <li>the second gate of a build follows the first at once, in the same worker, and gets no way to a build store: the
 *       policy that is there is the right one, and it stays;
 *   <li>a permitted publication may be tried again days later, after the operator corrected the network rule of the
 *       build store. The old policy would keep the build from its store for ever, so it is made again.
 * </ul>
 */
final class LatePolicy {
    /**
     * How long the old policy may take to go. A network plugin can hold it with a finalizer until its nodes are done.
     * The permit of a build that is read from a store lives 300 seconds at least, and its publisher reads for 120 at most.
     */
    static final Duration RENEW_WAIT = Duration.ofSeconds(20);

    private static final Duration POLL = Duration.ofSeconds(1);
    private static final Logger LOG = LoggerFactory.getLogger(LatePolicy.class);

    private final KubernetesClient client;
    private final String namespace;
    private final Duration renewWait;

    LatePolicy(KubernetesClient client, String namespace, Duration renewWait) {
        this.client = client;
        this.namespace = namespace;
        this.renewWait = renewWait;
    }

    /** @throws RuntimeCallFailedException when the wait for an old policy was interrupted, as a stop of the worker does */
    void open(UnitContext unit, LatePublisher kind) {
        NetworkPolicy policy = UnitPolicies.late(unit, unit.runId(), kind);
        Optional<KubernetesClientException> taken = createOrConflict(policy);
        if (taken.isEmpty() || kind == LatePublisher.GATE) {
            return;
        }
        if (kind == LatePublisher.PUSH) {
            throw taken.orElseThrow();
        }
        renew(policy);
    }

    /**
     * The chart's Role has no patch, so the old policy is deleted. A create is refused for as long as the old one is still
     * being deleted.
     *
     * <p>When that takes too long, the publisher goes on with the old policy. That opens nothing new: only this trusted
     * pod is selected, the old rule was the operator's own, and the namespace denies by default once the policy is gone.
     * At worst the publisher does not reach its store or the forge, or the policy goes during the push and the end is not
     * known. Both are rare, and to fail here would be worse: the permit would end with nothing tried.
     */
    private void renew(NetworkPolicy policy) {
        String name = policy.getMetadata().getName();
        long deadline = System.nanoTime() + renewWait.toNanos();
        policies().withName(name).delete();
        while (createOrConflict(policy).isPresent()) {
            if (System.nanoTime() > deadline) {
                LOG.warn("the old network policy {} is still there after {}; the publisher goes on with it. Look for a"
                        + " finalizer on it", name, renewWait);
                return;
            }
            pause(name);
        }
    }

    /** Creates the policy. Empty when that worked; the conflict when one with its name is there, or is being deleted. */
    private Optional<KubernetesClientException> createOrConflict(NetworkPolicy policy) {
        try {
            policies().resource(policy).create();
            return Optional.empty();
        } catch (KubernetesClientException refused) {
            if (refused.getCode() != HttpURLConnection.HTTP_CONFLICT) {
                throw refused;
            }
            return Optional.of(refused);
        }
    }

    private static void pause(String name) {
        try {
            Thread.sleep(POLL);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeCallFailedException("interrupted while the old network policy " + name + " was removed");
        }
    }

    private NonNamespaceOperation<NetworkPolicy, NetworkPolicyList, Resource<NetworkPolicy>> policies() {
        return client.network().v1().networkPolicies().inNamespace(namespace);
    }
}
