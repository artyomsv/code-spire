package dev.codespire.runtime.k8s;

import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.api.model.ContainerStateTerminated;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * What follows a unit's agent on a unit that writes to the claim: a run that pushes is published, and a held build is
 * gated ({@link LatePublisher#after}). The policy, the Secret with the write credential and the pod ({@link LatePod}) are
 * made now and not with the unit, so that credential is never in the cluster while untrusted code runs. Until now it is
 * only in this worker's memory.
 */
final class PublishStep {
    static final String NOT_HELD_HERE = "this worker does not hold the run's publisher";
    static final String AGENT_STILL_THERE = "the agent's pod had not ended";
    static final String CANCELLED = "the run was cancelled before its work was published";
    static final String POD_GONE = "the publisher pod is gone";
    private static final Duration SECOND_CANCEL_READ = Duration.ofSeconds(5);
    /** What a publisher itself exits with; any other code is the cluster's or the JVM's doing. */
    private static final int LAST_OWN_EXIT = 2;

    private final KubernetesRuntimeConfig config;
    private final UnitTeardown teardown;
    private final LatePod pods;
    /** The units this worker created whose agent's work has not been published or gated. */
    private final ConcurrentHashMap<String, UnitContext> held = new ConcurrentHashMap<>();

    PublishStep(KubernetesClient client, KubernetesRuntimeConfig config, HandoffStore handoff) {
        this.config = config;
        this.teardown = new UnitTeardown(client, config.namespace());
        this.pods = new LatePod(client, config, handoff);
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
        LatePod.Target target = new LatePod.Target(runId, LatePublisher.after(unit.spec()));
        try {
            Optional<String> blocked = blocked(runId, deadline);
            if (blocked.isPresent()) {
                return PublishEnd.notStarted(blocked.orElseThrow());
            }
            pods.create(unit, target.kind());
            // A cancel between the first read and the create found no publisher pod to delete. The seal still runs, so
            // this read may not wait long: after it the publisher may be at work.
            if (isCancelled(runId, System.nanoTime() + SECOND_CANCEL_READ.toNanos())) {
                return pods.withdrawn(target, CANCELLED);
            }
        } catch (KubernetesClientException refused) {
            return pods.withdrawn(target, "the publisher pod could not be created: " + ApiServerFault.describe(refused));
        } catch (RuntimeCallFailedException unreadable) {
            return pods.withdrawn(target, unreadable.getMessage());
        }
        return pods.started(target).orElseGet(() -> pods.ended(target, deadline, lines));
    }

    private Optional<String> blocked(String runId, long deadline) {
        if (isCancelled(runId, deadline)) {
            return Optional.of(CANCELLED);
        }
        // An agent that still runs could go on writing, and a pod that is gone has ended.
        Pod unitPod = pods.podOf(UnitNames.unitPod(runId), deadline);
        return unitPod == null || UnitOutcome.hasEnded(unitPod) ? Optional.empty() : Optional.of(AGENT_STILL_THERE);
    }

    /** What an ended publisher pod says, its lines handed over; {@code log} is empty when the pod went meanwhile. */
    static PublishEnd outcome(Pod pod, Optional<String> log, Consumer<String> lines) {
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

    private boolean isCancelled(String runId, long deadline) {
        return TransientReads.within(() -> teardown.isCancelled(runId), deadline,
                "could not read whether run " + runId + " was cancelled");
    }
}
