package dev.codespire.runtime.k8s;

import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.api.model.ContainerStateTerminated;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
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
    /** What the gate's container reads: the seconds that it may use for the build store. */
    static final String STORE_BUDGET_SECONDS = "SPIRE_STORE_BUDGET_SECONDS";
    /** What it also reads: the moment when that work must have ended, however late the gate started. */
    static final String STORE_UNTIL = "SPIRE_STORE_UNTIL_EPOCH_SECONDS";
    private static final Duration GATE_RESERVE = Duration.ofSeconds(60);
    /**
     * What a publisher itself exits with; any other code is the cluster's or the JVM's doing. The last one says that the
     * build store no longer has the build, and it comes before anything is pushed.
     */
    private static final int LAST_OWN_EXIT = 3;

    private final KubernetesRuntimeConfig config;
    private final UnitTeardown teardown;
    private final LatePod pods;
    /** The units this worker created whose agent's work has not been published, or not been parked for a held build. */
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

    /** One pod that follows the agent: of which unit, which pod, and when its time began. */
    private record Late(UnitContext unit, LatePod.Target target, long began, long deadline) {
    }

    private Late late(UnitContext unit) {
        long began = System.nanoTime();
        return new Late(unit, new LatePod.Target(unit.runId(), LatePublisher.after(unit.spec())), began,
                began + config.publishWindow().toNanos());
    }

    /** @param store what a gate that uploads gets beside its environment; empty for every other publisher */
    PublishEnd publish(String runId, Map<String, String> store, Consumer<String> lines) {
        UnitContext unit = held.get(runId);
        if (unit == null) {
            return PublishEnd.notStarted(NOT_HELD_HERE);
        }
        Late late = late(unit);
        if (late.target().kind() != LatePublisher.GATE) {
            held.remove(runId); // It pushes, so nothing may ever make it a second time.
        }
        return followed(late, store, lines);
    }

    /**
     * The gate of a held build once more, when nobody could read what the first one said. A gate only reads the claim, so a
     * second one finds what the first one found. It gets no way to a build store, and there is no third. Its time counts
     * from here, the removal of the first pod included.
     */
    PublishEnd gateAgain(String runId, Consumer<String> lines) {
        UnitContext unit = held.remove(runId);
        if (unit == null || LatePublisher.after(unit.spec()) != LatePublisher.GATE) {
            return PublishEnd.notStarted(NOT_HELD_HERE);
        }
        Late late = late(unit);
        return pods.removed(late.target()).map(PublishEnd::notStarted).orElseGet(() -> followed(late, Map.of(), lines));
    }

    private PublishEnd followed(Late late, Map<String, String> store, Consumer<String> lines) {
        LatePod.Target target = late.target();
        try {
            Optional<String> blocked = blocked(target.runId(), late.deadline());
            if (blocked.isPresent()) {
                return PublishEnd.notStarted(blocked.orElseThrow());
            }
            pods.openNetwork(late.unit(), target.kind());
            pods.create(late.unit(), target.kind(), withBudget(store, Duration.ofNanos(System.nanoTime() - late.began())));
            // A cancel between the first read and the create found no publisher pod to delete. The seal still runs, so
            // this read may not wait long: after it the publisher may be at work.
            if (isCancelled(target.runId(), System.nanoTime() + SECOND_CANCEL_READ.toNanos())) {
                return pods.withdrawn(target, CANCELLED);
            }
        } catch (KubernetesClientException refused) {
            return pods.withdrawn(target, "the publisher pod could not be created: " + ApiServerFault.describe(refused));
        } catch (RuntimeCallFailedException unreadable) {
            return pods.withdrawn(target, unreadable.getMessage());
        }
        return pods.started(target).orElseGet(() -> pods.ended(target, late.deadline(), lines));
    }

    /**
     * How long the gate may use for the upload, in two forms, and the gate takes the one that ends first. The seconds count
     * from the gate's own start: the publish timeout, less what this step already used. They are too many when the pod is
     * made or starts late. The moment is this step's own deadline, whatever happened before the gate started; the pod's
     * deadline is later, because it counts from the pod. The reserve is for the gate's last lines and its end.
     *
     * <p>The moment is by this worker's clock, and the gate compares it with its node's. A node that is ahead ends the
     * upload too early, and the build stays on its disk. A node that is behind leaves the seconds. An upload that still
     * passes the deadline costs no build, because the gate is then made once more ({@link #gateAgain}).
     */
    Map<String, String> withBudget(Map<String, String> store, Duration used) {
        if (store.isEmpty()) {
            return store;
        }
        long left = config.publish().timeout().minus(GATE_RESERVE).minus(used).toSeconds();
        Map<String, String> environment = new HashMap<>(store);
        environment.put(STORE_BUDGET_SECONDS, String.valueOf(Math.max(0, left)));
        Instant until = Instant.now().plus(config.publishWindow()).minus(used).minus(GATE_RESERVE);
        environment.put(STORE_UNTIL, String.valueOf(until.getEpochSecond()));
        return environment;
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
