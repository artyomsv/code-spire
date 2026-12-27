package dev.codespire.runtime.k8s;

import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * One publisher pod that runs after the agent ({@link LatePublisher}): its policy, its Secret with the write credential
 * and the pod are made together, and never with the unit. Its log is read whole once the pod has ended, not followed:
 * nothing has to react to a line, and a stream that breaks can then lose none.
 */
final class LatePod {
    private static final Duration POLL = Duration.ofSeconds(1);

    /** Which pod of which run. */
    record Target(String runId, LatePublisher kind) {
        String podName() {
            return kind.podName(runId);
        }

        String secretName() {
            return UnitNames.environmentSecret(runId, "publisher");
        }
    }

    private final KubernetesClient client;
    private final KubernetesRuntimeConfig config;
    private final UnitStart start;
    private final UnitTeardown teardown;
    private final HandoffStore handoff;
    private final LatePolicy policy;

    LatePod(KubernetesClient client, KubernetesRuntimeConfig config, HandoffStore handoff) {
        this.client = client;
        this.config = config;
        this.start = new UnitStart(client, config);
        this.teardown = new UnitTeardown(client, config.namespace());
        this.handoff = handoff;
        this.policy = new LatePolicy(client, config.namespace(), LatePolicy.RENEW_WAIT);
    }

    /** The policy of a push or a gate, before {@link #create}. */
    void openNetwork(UnitContext unit, LatePublisher kind) {
        policy.open(unit, kind);
    }

    /**
     * The policy of a permitted publication, in a step of its own before {@link #create}: it can wait for an older one to
     * go, and a permit is marked only after that. A worker that stops during the wait would leave a mark with no pod, and
     * that reads as "may have pushed".
     *
     * @return why the policy is not there in time; then no publisher may be made. Empty when it is there
     */
    Optional<String> renewNetwork(UnitContext unit) {
        return policy.renewed(unit);
    }

    /**
     * Only after {@link #openNetwork} or {@link #renewNetwork}. A permitted publication may be tried again after a pod
     * that never started or that could not read its build store. Its Secret may be there then, and it is made again,
     * because the credential may be newer. The arm may not read a Secret, so it deletes by name first.
     */
    void create(UnitContext unit, LatePublisher kind) {
        create(unit, kind, Map.of());
    }

    /**
     * @param store what a gate that sends the build to a build store gets beside its environment. No other publisher may
     *              have it: a permitted one starts days later and has no use for a link that writes
     */
    void create(UnitContext unit, LatePublisher kind, Map<String, String> store) {
        if (kind != LatePublisher.GATE && !store.isEmpty()) {
            throw new IllegalArgumentException("only the gate of a held build sends it to a build store");
        }
        String namespace = config.namespace();
        Target target = new Target(unit.runId(), kind);
<<<<<<< HEAD
        try {
            client.network().v1().networkPolicies().inNamespace(namespace)
                    .resource(UnitPolicies.late(unit, unit.runId(), kind)).create();
        } catch (KubernetesClientException exists) {
            if ((kind != LatePublisher.PERMITTED && kind != LatePublisher.OBSERVE) || exists.getCode() != HttpURLConnection.HTTP_CONFLICT) {
                throw exists;
            }
        }
        if (kind == LatePublisher.PERMITTED || kind == LatePublisher.OBSERVE) {
=======
        if (kind == LatePublisher.PERMITTED) {
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
            teardown.deleteSecret(target.secretName());
        }
        client.secrets().inNamespace(namespace).resource(UnitSecrets.publisher(unit, store)).create();
        client.pods().inNamespace(namespace).resource(PublisherPod.of(unit, handoff, kind)).create();
    }

    /** Empty once the publisher runs; otherwise how the publication ended without it. */
    Optional<PublishEnd> started(Target target) {
        try {
            start.awaitPublisher(target.podName());
            return Optional.empty();
        } catch (UnitNotStartedException e) {
            return mayHaveRun(target) ? Optional.empty() : Optional.of(withdrawn(target, e.detail()));
        }
    }

    /** The wait ends on one failed read too, and then the publisher may be at work: only its absence is proof. */
    boolean mayHaveRun(Target target) {
        try {
            Pod pod = client.pods().inNamespace(config.namespace()).withName(target.podName()).get();
            return pod != null && UnitStart.hasStarted(pod, PublisherPod.PUBLISHER);
        } catch (KubernetesClientException unreadable) {
            return true;
        }
    }

    /**
     * "Not started" is said only when the publisher had not started and the pod's delete was accepted: one that started
     * may have pushed, and a pod that stays may still push.
     */
    PublishEnd withdrawn(Target target, String reason) {
        boolean mayHaveRun = mayHaveRun(target);
        try {
            withdraw(target);
            return mayHaveRun ? PublishEnd.unread(reason) : PublishEnd.notStarted(reason);
        } catch (KubernetesClientException kept) {
            return PublishEnd.unread(reason + "; the publisher pod could not be removed: " + ApiServerFault.describe(kept));
        }
    }

    /** The Secret goes whatever the pod's delete answered: a credential with no pod serves nobody. */
    private void withdraw(Target target) {
        try {
            client.pods().inNamespace(config.namespace()).withName(target.podName())
                    .withGracePeriod(UnitTeardown.STOP_GRACE.toSeconds()).delete();
        } finally {
            teardown.deleteSecret(target.secretName());
        }
    }

    /**
     * Takes a gate's pod and Secret away and waits until the pod is gone: one that is still there may hold the claim, and
     * then a second could not start. A pod of a lost node stays for as long as nobody removes the node.
     *
     * @return why the pod is not known to be gone; empty when it is
     */
    Optional<String> removed(Target target) {
        long deadline = System.nanoTime() + UnitTeardown.PARK_WAIT.toNanos();
        try {
            withdraw(target);
            while (podOf(target.podName(), deadline) != null) {
                if (System.nanoTime() > deadline) {
                    return Optional.of("the first pod is still there after " + UnitTeardown.PARK_WAIT);
                }
                pause("interrupted while the pod " + target.podName() + " was removed");
            }
            return Optional.empty();
        } catch (KubernetesClientException refused) {
            return Optional.of("the first pod could not be removed: " + ApiServerFault.describe(refused));
        } catch (RuntimeCallFailedException unknown) {
            return Optional.of(unknown.getMessage());
        }
    }

    /** Waits for the pod's end and hands its lines over. The Secret goes with the end, whatever was read. */
    PublishEnd ended(Target target, long deadline, Consumer<String> lines) {
        try {
            Pod pod = awaitEnd(target.podName(), deadline);
            if (pod == null) {
                return PublishEnd.unread(PublishStep.POD_GONE);
            }
            return PublishStep.outcome(pod, logOf(target, deadline), lines);
        } catch (RuntimeCallFailedException | CutLogException unreadable) {
            return PublishEnd.unread(unreadable.getMessage());
        } finally {
            dropSecret(target);
        }
    }

    private Optional<String> logOf(Target target, long deadline) {
        return TransientReads.within(() -> new FinishedLog(client, config.namespace()).readLate(target), deadline,
                "could not read the publisher log of run " + target.runId());
    }

    /** The ended pod, or null when it is gone. */
    private Pod awaitEnd(String name, long deadline) {
        while (true) {
            Pod pod = podOf(name, deadline);
            if (pod == null || UnitOutcome.hasEnded(pod)) {
                return pod;
            }
            if (System.nanoTime() > deadline) {
                throw new RuntimeCallFailedException("the publisher pod " + name + " did not end within "
                        + config.publishWindow());
            }
            pause("interrupted while the publisher pod " + name + " was at work");
        }
    }

    private static void pause(String whenInterrupted) {
        try {
            Thread.sleep(POLL);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RuntimeCallFailedException(whenInterrupted);
        }
    }

    Pod podOf(String name, long deadline) {
        return TransientReads.within(
                () -> Optional.ofNullable(client.pods().inNamespace(config.namespace()).withName(name).get()),
                deadline, "could not read the pod " + name).orElse(null);
    }

    /**
     * No publisher is at work, so nothing needs the write credential. Best effort: the next cancel of the unit, and its
     * release, delete it too.
     */
    void dropSecret(Target target) {
        try {
            teardown.deleteSecret(target.secretName());
        } catch (KubernetesClientException kept) {
            // Kept until the next cancel or the release; the publication's outcome matters more.
        }
    }
}
