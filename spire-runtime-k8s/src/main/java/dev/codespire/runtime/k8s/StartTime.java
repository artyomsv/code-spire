package dev.codespire.runtime.k8s;

import java.time.Duration;

/**
 * The time of one create's waits. The proxies have the start timeout. Everything after them has one limit, which begins
 * once and does not begin again when the pods are moved: the worker's ack budget counts it once
 * ({@link KubernetesRuntimeConfig#unitHoldWindow()}), and the fetch proxy closes itself by it.
 */
final class StartTime {

    private final Duration unitStartTimeout;
    private final Duration agentLimit;
    private final long proxiesBy;
    /** Null until the first proxies have started, or were removed. */
    private Long end;

    StartTime(KubernetesRuntimeConfig config) {
        this.unitStartTimeout = config.unitStartTimeout();
        this.agentLimit = config.unitStartTimeout().plus(config.sealDeadline()).plus(config.initTimeout());
        this.proxiesBy = System.nanoTime() + unitStartTimeout.toNanos();
    }

    /** One wait: its limit as a failure names it, its end, and how long its pod may be without a node. */
    record Wait(Duration limit, long deadline, FullNodeWait room) {
    }

    Wait forProxies(FullNodeWait room) {
        return new Wait(end == null ? unitStartTimeout : agentLimit, proxiesEnd(), room);
    }

    long proxiesEnd() {
        return end == null ? proxiesBy : end;
    }

    Wait forTheAgent(FullNodeWait room) {
        return new Wait(agentLimit, end(), room);
    }

    long end() {
        if (end == null) {
            end = System.nanoTime() + agentLimit.toNanos();
        }
        return end;
    }
}
