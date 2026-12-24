package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.factory.RunTarget;
import java.util.List;

/**
 * One run worker that takes factory work now, and what it has.
 *
 * @param slots      how many runs it takes at a time
 * @param partitions the partitions of {@code cs.run-commands} that it owns, or none when no worker names any
 * @param listed     how many ids its own status lists
 * @param sent       how many commands are on their way to it, which it did not list yet
 */
record WorkerLoad(String workerId, int slots, List<Integer> partitions, int listed, int sent) {

    WorkerLoad {
        partitions = List.copyOf(partitions);
    }

    int taken() {
        return listed + sent;
    }

    /** Below zero when more was sent than it takes: a {@code /fix} and a manual run do not wait. */
    int room() {
        return slots - taken();
    }

    int free() {
        return Math.max(0, room());
    }

    RunTarget target(String commandId) {
        return partitions.isEmpty() ? RunTarget.BY_KEY
                : new RunTarget(workerId, partitions.get(Math.floorMod(commandId.hashCode(), partitions.size())));
    }
}
