package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.factory.RunTarget;
import java.util.List;

/**
 * One run worker that takes factory work now, and what it has.
 *
 * @param slots      how many runs it takes at a time
 * @param partitions the partitions of {@code cs.run-commands} that it owns, or none when no worker names any
 * @param listed     how many ids its own status lists
 * @param finished   how many of those are finished builds: they count against the total ({@link SlotCount})
 * @param sent       how many commands are on their way to it, which it did not list yet
 */
record WorkerLoad(String workerId, int slots, List<Integer> partitions, int listed, int finished, int sent) {

    WorkerLoad {
        partitions = List.copyOf(partitions);
    }

    int taken() {
        return listed - finished + sent;
    }

    /**
     * For the choice between workers, so a thread that did not end yet counts too. Below zero when more was sent than it
     * takes: a {@code /fix} and a manual run do not wait.
     */
    int room() {
        return slots - listed - sent;
    }

    int free() {
        return Math.max(0, slots - taken());
    }

    RunTarget target(String commandId) {
        return partitions.isEmpty() ? RunTarget.BY_KEY
                : new RunTarget(workerId, partitions.get(Math.floorMod(commandId.hashCode(), partitions.size())));
    }
}
