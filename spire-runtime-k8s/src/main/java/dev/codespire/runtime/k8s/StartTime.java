package dev.codespire.runtime.k8s;

import io.fabric8.kubernetes.api.model.Pod;
import java.time.Duration;
import java.util.function.Consumer;

/**
 * The time of one create's waits. The proxies have the start timeout. Everything after them has one limit, which begins
 * once and does not begin again when the pods are moved: the worker's ack budget counts it once
 * ({@link KubernetesRuntimeConfig#unitHoldWindow()}), and the fetch proxy closes itself by it.
 */
final class StartTime {

    private final Duration unitStartTimeout;
    private final Duration agentLimit;
    private final long proxiesBy;
    /** Null until the first proxies have started, or were really removed. */
    private Long end;

    /** Made when the first proxy pods are created: a slow API server takes nothing from their time. */
    StartTime(KubernetesRuntimeConfig config) {
        this.unitStartTimeout = config.unitStartTimeout();
        this.agentLimit = config.unitStartTimeout().plus(config.sealDeadline()).plus(config.initTimeout());
        this.proxiesBy = System.nanoTime() + unitStartTimeout.toNanos();
    }

    /**
     * One wait: its limit as a failure names it, its end, and how long its pod may be without a node or without an image.
     *
     * @param betweenLooks what is done after each look at the pod that did not end the wait
     */
    record Wait(Duration limit, long deadline, FullNodeWait room, ImagePullWait images, Consumer<Pod> betweenLooks) {

        /** For a pod that is waited for more than once: the time of a missing image goes on. */
        Wait with(ImagePullWait sameImages) {
            return new Wait(limit, deadline, room, sameImages, betweenLooks);
        }

        Wait doing(Consumer<Pod> between) {
            return new Wait(limit, deadline, room, images, between);
        }
    }

    private Wait waiting(Duration limit, long deadline, FullNodeWait room) {
        return new Wait(limit, deadline, room, new ImagePullWait(unitStartTimeout), pod -> { });
    }

    Wait forProxies(FullNodeWait room) {
        return waiting(end == null ? unitStartTimeout : agentLimit, proxiesEnd(), room);
    }

    long proxiesEnd() {
        return end == null ? proxiesBy : end;
    }

    Wait forTheAgent(FullNodeWait room) {
        return waiting(agentLimit, end(), room);
    }

    long end() {
        begin(provisionalEnd());
        return end;
    }

    /** The end if everything after the first proxies begins now. A removal that may still find nothing to do asks for it. */
    long provisionalEnd() {
        return end == null ? System.nanoTime() + agentLimit.toNanos() : end;
    }

    /** Settles the end, unless it is settled already. */
    void begin(long newEnd) {
        if (end == null) {
            end = newEnd;
        }
    }
}
