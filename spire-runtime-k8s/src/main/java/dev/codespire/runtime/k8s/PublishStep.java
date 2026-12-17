package dev.codespire.runtime.k8s;

import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.runtime.UnitNotStartedException;
import io.fabric8.kubernetes.api.model.ContainerStateTerminated;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Publishes a pushing unit's work after its agent has ended: the policy, the Secret with the write credential and the
 * publisher pod ({@link PublisherPod}) are made now and not with the unit, so that credential is never in the cluster
 * while untrusted code runs. Until now it is only in this worker's memory.
 *
 * <p>The pod's log is read whole once the pod has ended, not followed: nothing has to react to a line, and a stream that
 * breaks can then lose none.
 */
final class PublishStep {

    static final String NOT_HELD_HERE = "this worker does not hold the run's publisher";

    static final String AGENT_STILL_THERE = "the agent's pod had not ended";

    static final String CANCELLED = "the run was cancelled before its work was published";

    static final String POD_GONE = "the publisher pod is gone";

    static final String NEVER_RAN = "the publisher pod ended before its publisher started";

    static final String OVERDUE = "the publisher pod is past its time and has not ended";

    private static final Duration POLL = Duration.ofSeconds(1);

    private static final Duration SECOND_CANCEL_READ = Duration.ofSeconds(5);

    /** On top of the window, for the kubelet to end a pod at its deadline. */
    private static final Duration OVERDUE_MARGIN = Duration.ofMinutes(2);

    /** What {@code spire-publish} itself exits with; any other code is the cluster's or the JVM's doing. */
    private static final int LAST_OWN_EXIT = 2;

    private final KubernetesClient client;

    private final KubernetesRuntimeConfig config;

    private final UnitStart start;

    private final UnitTeardown teardown;

    private final HandoffStore handoff;

    /** The pushing units this worker created and has not published. */
    private final ConcurrentHashMap<String, UnitContext> held = new ConcurrentHashMap<>();

    private final Clock clock;

    PublishStep(KubernetesClient client, KubernetesRuntimeConfig config, HandoffStore handoff) {
        this(client, config, handoff, Clock.systemUTC());
    }

    /** @param clock what a pod's age is measured against, so a test can make one old */
    PublishStep(KubernetesClient client, KubernetesRuntimeConfig config, HandoffStore handoff, Clock clock) {
        this.clock = clock;
        this.client = client;
        this.config = config;
        this.start = new UnitStart(client, config);
        this.teardown = new UnitTeardown(client, config.namespace());
        this.handoff = handoff;
    }

    void hold(UnitContext unit) {
        held.put(unit.runId(), unit);
    }

    void forget(String runId) {
        held.remove(runId);
    }

    PublishEnd publish(String runId, Consumer<String> lines) {
        long deadline = System.nanoTime() + config.publishWindow().toNanos();
        UnitContext unit = held.remove(runId);
        if (unit == null) {
            return PublishEnd.notStarted(NOT_HELD_HERE);
        }
        try {
            Optional<String> blocked = blocked(runId, deadline);
            if (blocked.isPresent()) {
                return PublishEnd.notStarted(blocked.orElseThrow());
            }
            create(unit);
            // A cancel between the first read and the create found no publisher pod to delete. The seal still runs, so
            // this read may not wait long: after it the publisher may be at work.
            if (isCancelled(runId, System.nanoTime() + SECOND_CANCEL_READ.toNanos())) {
                return withdrawn(runId, CANCELLED);
            }
        } catch (KubernetesClientException refused) {
            return withdrawn(runId, "the publisher pod could not be created: " + ApiServerFault.describe(refused));
        } catch (RuntimeCallFailedException unreadable) {
            return withdrawn(runId, unreadable.getMessage());
        }
        return started(runId).orElseGet(() -> ended(runId, deadline, lines));
    }

    /** What the publisher pod of a run did whose worker is gone; never waits. */
    PublishEnd abandoned(String runId, Consumer<String> lines) {
        long now = System.nanoTime();
        Pod pod = podOf(UnitNames.publisherPod(runId), now);
        if (pod == null) {
            return PublishEnd.beside();
        }
        boolean started = UnitStart.hasStarted(pod, PublisherPod.PUBLISHER);
        if (UnitOutcome.hasEnded(pod)) {
            return started ? outcome(pod, runId, now, lines) : PublishEnd.notStarted(NEVER_RAN);
        }
        if (!isOverdue(pod)) {
            return PublishEnd.running();
        }
        return started ? PublishEnd.unread(OVERDUE) : PublishEnd.notStarted(OVERDUE);
    }

    /** A pod that was never placed has no start time, and one on a lost node never ends: its deadline ends neither. */
    private boolean isOverdue(Pod pod) {
        Instant created = Instant.parse(pod.getMetadata().getCreationTimestamp());
        return created.plus(config.publishWindow()).plus(OVERDUE_MARGIN).isBefore(clock.instant());
    }

    private Optional<String> blocked(String runId, long deadline) {
        if (isCancelled(runId, deadline)) {
            return Optional.of(CANCELLED);
        }
        // An agent that still runs could go on writing, and a pod that is gone has ended.
        Pod unitPod = podOf(UnitNames.unitPod(runId), deadline);
        return unitPod == null || UnitOutcome.hasEnded(unitPod) ? Optional.empty() : Optional.of(AGENT_STILL_THERE);
    }

    private void create(UnitContext unit) {
        String namespace = config.namespace();
        client.network().v1().networkPolicies().inNamespace(namespace)
                .resource(UnitPolicies.publisher(unit.runId(), config, unit.anchor())).create();
        client.secrets().inNamespace(namespace).resource(UnitSecrets.publisher(unit)).create();
        client.pods().inNamespace(namespace).resource(PublisherPod.of(unit, handoff)).create();
    }

    /** Empty once the publisher runs; otherwise how the publication ended without it. */
    private Optional<PublishEnd> started(String runId) {
        try {
            start.awaitPublisher(runId);
            return Optional.empty();
        } catch (UnitNotStartedException e) {
            return mayHaveRun(runId) ? Optional.empty() : Optional.of(withdrawn(runId, e.detail()));
        }
    }

    /** The wait ends on one failed read too, and then the publisher may be at work: only its absence is proof. */
    private boolean mayHaveRun(String runId) {
        try {
            Pod pod = client.pods().inNamespace(config.namespace()).withName(UnitNames.publisherPod(runId)).get();
            return pod != null && UnitStart.hasStarted(pod, PublisherPod.PUBLISHER);
        } catch (KubernetesClientException unreadable) {
            return true;
        }
    }

    /**
     * "Not started" is said only when the publisher had not started and the pod's delete was accepted: one that started
     * may have pushed, and a pod that stays may still push.
     */
    private PublishEnd withdrawn(String runId, String reason) {
        boolean mayHaveRun = mayHaveRun(runId);
        try {
            teardown.withdrawPublisher(runId);
            return mayHaveRun ? PublishEnd.unread(reason) : PublishEnd.notStarted(reason);
        } catch (KubernetesClientException kept) {
            return PublishEnd.unread(reason + "; the publisher pod could not be removed: " + ApiServerFault.describe(kept));
        }
    }

    private PublishEnd ended(String runId, long deadline, Consumer<String> lines) {
        try {
            Pod pod = awaitEnd(runId, deadline);
            if (pod == null) {
                return PublishEnd.unread(POD_GONE);
            }
            return outcome(pod, runId, deadline, lines);
        } catch (RuntimeCallFailedException unreadable) {
            return PublishEnd.unread(unreadable.getMessage());
        } finally {
            dropSecret(runId);
        }
    }

    private PublishEnd outcome(Pod pod, String runId, long deadline, Consumer<String> lines) {
        Optional<String> log = TransientReads.within(
                () -> new FinishedLog(client, config.namespace()).readPublication(runId), deadline,
                "could not read the publisher log of run " + runId);
        if (log.isEmpty()) {
            return PublishEnd.unread(POD_GONE);
        }
        log.orElseThrow().lines().forEach(lines);
        return oddExit(pod).map(PublishEnd::unread).orElseGet(PublishEnd::ended);
    }

    /** A publisher that was killed (its memory, the pod's deadline) may have pushed before it could say so. */
    static Optional<String> oddExit(Pod pod) {
        ContainerStateTerminated end = UnitOutcome.terminatedOf(pod, PublisherPod.PUBLISHER);
        if (end == null || end.getExitCode() == null) {
            return Optional.of("the publisher pod ended and its publisher's exit is not known");
        }
        int exit = end.getExitCode();
        return exit >= 0 && exit <= LAST_OWN_EXIT ? Optional.empty()
                : Optional.of("the publisher was stopped with exit " + exit
                        + (end.getReason() == null ? "" : " (" + end.getReason() + ")"));
    }

    /** The ended pod, or null when it is gone. */
    private Pod awaitEnd(String runId, long deadline) {
        String name = UnitNames.publisherPod(runId);
        while (true) {
            Pod pod = podOf(name, deadline);
            if (pod == null || UnitOutcome.hasEnded(pod)) {
                return pod;
            }
            if (System.nanoTime() > deadline) {
                throw new RuntimeCallFailedException("the publisher pod " + name + " did not end within "
                        + config.publishWindow());
            }
            try {
                Thread.sleep(POLL);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new RuntimeCallFailedException("interrupted while the publisher pod " + name + " was at work");
            }
        }
    }

    private Pod podOf(String name, long deadline) {
        return TransientReads.within(
                () -> Optional.ofNullable(client.pods().inNamespace(config.namespace()).withName(name).get()),
                deadline, "could not read the pod " + name).orElse(null);
    }

    private boolean isCancelled(String runId, long deadline) {
        return TransientReads.within(() -> teardown.isCancelled(runId), deadline,
                "could not read whether run " + runId + " was cancelled");
    }

    /** The publisher has ended, so nothing needs the write credential. Best effort: destroy deletes it anyway. */
    private void dropSecret(String runId) {
        try {
            teardown.deleteSecret(UnitNames.environmentSecret(runId, "publisher"));
        } catch (KubernetesClientException kept) {
            // Kept until destroy; the publication's outcome matters more.
        }
    }
}
