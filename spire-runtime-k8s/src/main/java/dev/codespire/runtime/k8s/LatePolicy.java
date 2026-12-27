package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicy;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicyList;
import io.fabric8.kubernetes.api.model.networking.v1.NetworkPolicySpec;
import io.fabric8.kubernetes.client.Client;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import io.fabric8.kubernetes.client.RequestConfig;
import io.fabric8.kubernetes.client.RequestConfigBuilder;
import io.fabric8.kubernetes.client.dsl.NonNamespaceOperation;
import io.fabric8.kubernetes.client.dsl.Resource;
import java.net.HttpURLConnection;
import java.time.Duration;
import java.util.Optional;
import java.util.function.Function;

/**
 * The network policy of one late publisher pod ({@link LatePod}). A policy with its name may be there already, and what
 * then happens depends on the publisher:
 * <ul>
 *   <li>a run's push happens once, so a policy that is there is a fault;
 *   <li>the second gate of a build follows the first at once, in the same worker, and gets no way to a build store: the
 *       policy that is there is the right one, and it stays;
 *   <li>a permitted publication may be tried again days later, after the operator corrected the network rule of the
 *       build store. The old policy would keep the build from its store for ever, so it is replaced ({@link #renewed}).
 * </ul>
 */
final class LatePolicy {
    /**
     * How long the whole step may take for a publisher that reads the store, the time in which an old policy goes included. A
     * network plugin can hold it with a finalizer until its nodes are done. The permit of such a build lives 300 seconds at
     * least, and its publisher reads for 120 at most.
     */
    static final Duration RENEW_WAIT = Duration.ofSeconds(20);

    /**
     * The same for a publisher that reads the disk. Its permit may live for 30 seconds only, and the pod, the clone and the
     * push need most of them. After this time the permit goes back unmarked, and another one comes a minute later.
     */
    static final Duration DISK_WAIT = Duration.ofSeconds(5);

    private static final Duration POLL = Duration.ofSeconds(1);

    private final KubernetesClient client;
    private final String namespace;
    private final Duration renewWait;

    LatePolicy(KubernetesClient client, String namespace, Duration renewWait) {
        this.client = client;
        this.namespace = namespace;
        this.renewWait = renewWait;
    }

    /** For a push and for a gate. A permitted publication has {@link #renewed}. */
    void open(UnitContext unit, LatePublisher kind) {
        try {
            client.network().v1().networkPolicies().inNamespace(namespace)
                    .resource(UnitPolicies.late(unit, unit.runId(), kind)).create();
        } catch (KubernetesClientException refused) {
            if ((kind != LatePublisher.GATE && kind != LatePublisher.OBSERVE) || !isConflict(refused)) {
                throw refused;
            }
        }
    }

    /**
     * Makes sure that the policy of a permitted publication is there and stays. The chart's Role has no patch, so a policy
     * that is wrong is deleted, and a create is refused for as long as the old one is still being deleted.
     *
     * <p>A policy that is being deleted is never used: when it goes during the push, the push may be cut, and nobody knows
     * its end. So when the time is over, nothing is started. No request and no pause goes on after that time.
     *
     * @return why the policy is not there in time, or empty when it is there
     * @throws RuntimeCallFailedException when the API server refused, or the wait was interrupted, as a stop of the worker does
     */
    Optional<String> renewed(UnitContext unit) {
        NetworkPolicy wanted = UnitPolicies.late(unit, unit.runId(), LatePublisher.PERMITTED);
        Duration wait = waitOf(unit);
        long deadline = System.nanoTime() + wait.toNanos();
        boolean isOldSeen = false;
        try {
            while (leftUntil(deadline).isPositive()) {
                if (isCreated(wanted, deadline)) {
                    return Optional.empty();
                }
                isOldSeen = true;
                if (isUsable(unit, wanted, deadline)) {
                    return Optional.empty();
                }
                pause(wanted.getMetadata().getName(), deadline);
            }
        } catch (RuntimeCallFailedException failed) {
            // A request that failed until the deadline ends as an old policy that stayed does: the permit is given back.
            boolean isTimeOver = leftUntil(deadline).compareTo(TransientReads.PAUSE) <= 0;
            if (Thread.currentThread().isInterrupted() || !isTimeOver) {
                throw failed;
            }
            return Optional.of((isOldSeen ? notReplaced(wanted, wait) + "; the last answer: " : "") + failed.getMessage());
        }
        return Optional.of(notReplaced(wanted, wait));
    }

    private Duration waitOf(UnitContext unit) {
        return HeldPublication.needsClaim(unit.spec()) && DISK_WAIT.compareTo(renewWait) < 0 ? DISK_WAIT : renewWait;
    }

    /** Only after an old policy was seen: a finalizer is no cause of a server that fails. */
    private static String notReplaced(NetworkPolicy wanted, Duration wait) {
        return "the old network policy " + wanted.getMetadata().getName() + " was not replaced within " + wait.toSeconds()
                + " s; look for a finalizer on it";
    }

    private boolean isCreated(NetworkPolicy wanted, long deadline) {
        return asked(policies -> {
            try {
                policies.resource(wanted).create();
                return true;
            } catch (KubernetesClientException refused) {
                if (isConflict(refused)) {
                    return false;
                }
                throw refused;
            }
        }, deadline);
    }

    /** Whether the policy that is there may stay. One that may not is deleted here. */
    private boolean isUsable(UnitContext unit, NetworkPolicy wanted, long deadline) {
        Optional<NetworkPolicy> old = existing(wanted, deadline);
        if (old.isEmpty() || old.orElseThrow().getMetadata().getDeletionTimestamp() != null) {
            return false;
        }
        // A publisher that reads its build from the disk needs no rule of a store, and it has no time for a new policy.
        if (HeldPublication.needsClaim(unit.spec()) || isSame(old.orElseThrow().getSpec(), wanted.getSpec())) {
            return true;
        }
        delete(old.orElseThrow(), deadline);
        return false;
    }

    /**
     * Only the policy that was compared. The answer to a delete can be lost, and before the retry an operator may have made
     * the right policy under the same name. The API server then answers with a conflict, and the caller looks again.
     */
    private void delete(NetworkPolicy compared, long deadline) {
        asked(policies -> {
            try {
                policies.withName(compared.getMetadata().getName())
                        .lockResourceVersion(compared.getMetadata().getResourceVersion()).delete();
                return true;
            } catch (KubernetesClientException refused) {
                if (isConflict(refused)) {
                    return false;
                }
                throw refused;
            }
        }, deadline);
    }

    /** Listed, not read by name: the chart's Role may list policies and not get one. */
    private Optional<NetworkPolicy> existing(NetworkPolicy wanted, long deadline) {
        String unitLabel = wanted.getMetadata().getLabels().get(UnitNames.UNIT_LABEL);
        return asked(policies -> policies.withLabel(UnitNames.UNIT_LABEL, unitLabel).list().getItems(), deadline).stream()
                .filter(policy -> wanted.getMetadata().getName().equals(policy.getMetadata().getName())).findFirst();
    }

    /**
     * Compared as both read from JSON, so an empty list and one that is absent are the same. The API server fills a port's
     * protocol and the policy types when they are absent; {@link UnitPolicies} states both. A field that it leaves to the
     * server would make each policy look wrong, and that costs time and nothing else.
     */
    private boolean isSame(NetworkPolicySpec there, NetworkPolicySpec wanted) {
        return client.getKubernetesSerialization().clone(wanted).equals(client.getKubernetesSerialization().clone(there));
    }

    /** One request, tried again on a fault that can pass. Neither it nor a retry goes on after the deadline. */
    private <T> T asked(Function<NonNamespaceOperation<NetworkPolicy, NetworkPolicyList, Resource<NetworkPolicy>>, T> request,
            long deadline) {
        return TransientReads.within(() -> request.apply(boundedBy(deadline)
                .resources(NetworkPolicy.class, NetworkPolicyList.class).inNamespace(namespace)), deadline,
                "the publisher's network policy could not be made");
    }

    /**
     * The same connection with a shorter time limit. The client's own retries are off, because each of them would get the
     * whole limit again. Zero milliseconds would mean no limit.
     */
    private Client boundedBy(long deadline) {
        RequestConfig bounded = new RequestConfigBuilder(client.getConfiguration().getRequestConfig())
                .withRequestTimeout((int) Math.max(1, leftUntil(deadline).toMillis()))
                .withRequestRetryBackoffLimit(0).build();
        return client.newClient(bounded);
    }

    private static boolean isConflict(KubernetesClientException refused) {
        return refused.getCode() == HttpURLConnection.HTTP_CONFLICT;
    }

    private static Duration leftUntil(long deadline) {
        return Duration.ofNanos(deadline - System.nanoTime());
    }

    /** A whole second near the deadline would go past it. */
    static Duration pauseWithin(Duration left) {
        return left.compareTo(POLL) < 0 ? left : POLL;
    }

    private static void pause(String name, long deadline) {
        try {
            Thread.sleep(pauseWithin(leftUntil(deadline)));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeCallFailedException("interrupted while the old network policy " + name + " was removed");
        }
    }
}
