package dev.codespire.runtime.k8s;

import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.net.HttpURLConnection;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * One publisher pod that runs after the agent ({@link LatePublisher}): its policy, its Secret with the write credential
 * and the pod are made together, and never with the unit. Its log is read whole once the pod has ended, not followed:
 * nothing has to react to a line, and a stream that breaks can then lose none. A gate that also sends the build to a build
 * store is read once before that too ({@link GateCopy}).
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

    LatePod(KubernetesClient client, KubernetesRuntimeConfig config, HandoffStore handoff) {
        this.client = client;
        this.config = config;
        this.start = new UnitStart(client, config);
        this.teardown = new UnitTeardown(client, config.namespace());
        this.handoff = handoff;
    }

    /**
     * A permitted publication may be tried again after a pod that never started: its policy is still there, and its
     * Secret may be. The policy is the same one, so it stays; the Secret is made again, because the permit's credential
     * may be newer. The arm may not read a Secret, so it deletes by name first.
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
        try {
            client.network().v1().networkPolicies().inNamespace(namespace)
                    .resource(UnitPolicies.late(unit, unit.runId(), kind)).create();
        } catch (KubernetesClientException exists) {
            if (kind != LatePublisher.PERMITTED || exists.getCode() != HttpURLConnection.HTTP_CONFLICT) {
                throw exists;
            }
        }
        if (kind == LatePublisher.PERMITTED) {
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
                    .withGracePeriod(KubernetesRunRuntime.STOP_GRACE.toSeconds()).delete();
        } finally {
            teardown.deleteSecret(target.secretName());
        }
    }

    /** How a pod is waited for: until when, who gets its lines, and what is kept of its log meanwhile. */
    private record Wait(long deadline, Consumer<String> lines, GateCopy copy) {
    }

    /** Waits for the pod's end and hands its lines over. The Secret goes with the end, whatever was read. */
    PublishEnd ended(Target target, long deadline, Consumer<String> lines) {
        return ended(target, new Wait(deadline, lines, GateCopy.none()));
    }

    /**
     * The same for a gate that sends the build to a build store when its own work is done. Its lines up to there are handed
     * over even when its pod is gone, or is still at work at the deadline; the end is unread then.
     */
    PublishEnd endedAfterUpload(Target target, long deadline, Consumer<String> lines) {
        FinishedLog log = new FinishedLog(client, config.namespace());
        return ended(target, new Wait(deadline, lines, new GateCopy(() -> log.readLate(target))));
    }

    private PublishEnd ended(Target target, Wait wait) {
        try {
            Pod pod = awaitEnd(target.podName(), wait);
            Optional<String> log = pod == null ? Optional.empty() : logOf(target, wait.deadline());
            if (log.isEmpty()) {
                return wait.copy().unread(PublishStep.POD_GONE, wait.lines());
            }
            return PublishStep.outcome(pod, log.map(wait.copy()::orThis), wait.lines());
        } catch (RuntimeCallFailedException | CutLogException unreadable) {
            return wait.copy().unread(unreadable.getMessage(), wait.lines());
        } finally {
            dropSecret(target);
        }
    }

    private Optional<String> logOf(Target target, long deadline) {
        return TransientReads.within(() -> new FinishedLog(client, config.namespace()).readLate(target), deadline,
                "could not read the publisher log of run " + target.runId());
    }

    /** The ended pod, or null when it is gone. */
    private Pod awaitEnd(String name, Wait wait) {
        while (true) {
            Pod pod = podOf(name, wait.deadline());
            if (pod == null || UnitOutcome.hasEnded(pod)) {
                return pod;
            }
            if (System.nanoTime() > wait.deadline()) {
                throw new RuntimeCallFailedException("the publisher pod " + name + " did not end within "
                        + config.publishWindow());
            }
            wait.copy().look();
            try {
                Thread.sleep(POLL);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeCallFailedException("interrupted while the publisher pod " + name + " was at work");
            }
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
