package dev.codespire.runtime.k8s;

import dev.codespire.runtime.PublishEnd;
import io.fabric8.kubernetes.api.model.Pod;
import io.fabric8.kubernetes.client.KubernetesClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * What the publisher pod of a run did whose worker is gone, for the orphan watchdog. Never waits. A publisher pod is
 * bare, so a drained or removed node takes it with its log; its policy, which {@link PublishStep} makes first and only
 * the unit's teardown removes, still says that there was one.
 */
final class AbandonedPublisher {

    static final String NEVER_RAN = "the publisher pod ended before its publisher started";

    static final String OVERDUE = "the publisher pod is past its time and has not ended";

    static final String GONE = "the publisher pod was made, or was about to be, and is gone";

    /** On top of the window, for the kubelet to end a pod at its deadline. */
    private static final Duration OVERDUE_MARGIN = Duration.ofMinutes(2);

    private final KubernetesClient client;

    private final KubernetesRuntimeConfig config;

    /** What a pod's age is measured against, so a test can make one old. */
    private final Clock clock;

    AbandonedPublisher(KubernetesClient client, KubernetesRuntimeConfig config, Clock clock) {
        this.client = client;
        this.config = config;
        this.clock = clock;
    }

    PublishEnd read(String runId, Consumer<String> lines) {
        Pod pod = once("could not read the publisher pod of run " + runId, () -> Optional.ofNullable(client.pods()
                .inNamespace(config.namespace()).withName(UnitNames.publisherPod(runId)).get())).orElse(null);
        if (pod == null) {
            return hasPolicy(runId) ? PublishEnd.unread(GONE) : PublishEnd.beside();
        }
        boolean started = UnitStart.hasStarted(pod, PublisherPod.PUBLISHER);
        if (UnitOutcome.hasEnded(pod)) {
            return started ? ended(pod, runId, lines) : PublishEnd.notStarted(NEVER_RAN);
        }
        if (!isOverdue(pod)) {
            return PublishEnd.running();
        }
        return started ? PublishEnd.unread(OVERDUE) : PublishEnd.notStarted(OVERDUE);
    }

    /**
     * A log that reached its bound is unread for good, not a read to try again: left to the next sweep it would be
     * "still at work" for ever, the run never reported and its unit never reclaimed.
     */
    private PublishEnd ended(Pod pod, String runId, Consumer<String> lines) {
        try {
            return PublishStep.outcome(pod, log(runId), lines);
        } catch (CutLogException cut) {
            return PublishEnd.unread(cut.getMessage());
        }
    }

    private Optional<String> log(String runId) {
        return once("could not read the publisher log of run " + runId,
                () -> new FinishedLog(client, config.namespace()).readPublication(runId));
    }

    /** Listed, not read by name: the chart's Role may not get a policy. */
    private boolean hasPolicy(String runId) {
        return once("could not list the policies of run " + runId, () -> client.network().v1().networkPolicies()
                .inNamespace(config.namespace()).withLabel(UnitNames.UNIT_LABEL, UnitNames.digest(runId)).list().getItems())
                .stream().anyMatch(policy -> UnitNames.publisherPolicy(runId).equals(policy.getMetadata().getName()));
    }

    /** One try; the next sweep is the retry. */
    private static <T> T once(String what, Supplier<T> read) {
        return TransientReads.within(read, System.nanoTime(), what);
    }

    /** A pod that was never placed has no start time, and one on a lost node never ends: its deadline ends neither. */
    private boolean isOverdue(Pod pod) {
        Instant created = Instant.parse(pod.getMetadata().getCreationTimestamp());
        return created.plus(config.publishWindow()).plus(OVERDUE_MARGIN).isBefore(clock.instant());
    }
}
