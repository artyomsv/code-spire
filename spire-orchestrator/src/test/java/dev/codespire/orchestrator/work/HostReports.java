package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunWorkerStatus;
import java.time.Instant;
import java.util.List;

/** What the run workers of two hosts report. One worker for each host, named after it. */
final class HostReports {

    static final String HOST_A = "docker:TEST-a";
    static final String HOST_B = "docker:TEST-b";

    private final RunWorkerStatusConsumer statuses;
    private final FactorySlots slots;
    private long sequence;

    HostReports(RunWorkerStatusConsumer statuses, FactorySlots slots) {
        this.statuses = statuses;
        this.slots = slots;
    }

    /** It takes builds, and has room for one beside everything that other tests left open. */
    void takesBuilds(String host) {
        report(host, slots.usage().inUse() + 1, false);
    }

    /** Its build lane is off. It still publishes. */
    void takesNoBuilds(String host) {
        report(host, 0, false);
    }

    void stops(String host) {
        report(host, 0, true);
    }

    private void report(String host, int buildSlots, boolean isStopped) {
        statuses.keep(new RunWorkerStatus("TEST-worker-of-" + host, "TEST", buildSlots, ++sequence, Instant.EPOCH,
                List.of(HOST_A.equals(host) ? 0 : 1), List.of(), isStopped, host));
    }
}
