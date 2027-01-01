package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.factory.RunTarget;
import java.util.Comparator;
import java.util.List;

/**
 * One run worker that takes factory work now, and what it has.
 *
 * @param slots      how many runs it takes at a time
 * @param partitions the partitions of {@code cs.run-commands} that it owns, or none when no worker names any
 * @param listed     how many ids its own status lists
 * @param finished   how many of those are finished builds: they are counted apart ({@link SlotCount})
 * @param sent       how many commands are on their way to it, which it did not list yet, with the open runs that an absent
 *                   worker of its host left there
 * @param host       the host of its run units, or null when it does not say
 * @param reserved   how many finished builds keep a slot here for their check, because not every host can read them
 * @param makesImages whether it can make the images of a check with tools
 */
record WorkerLoad(String workerId, int slots, List<Integer> partitions, int listed, int finished, int sent, String host, int reserved,
                  boolean makesImages) {

    /** The greatest one has the most room, and is the first by id of those. */
    static final Comparator<WorkerLoad> MOST_ROOM = Comparator.comparingInt(WorkerLoad::room)
            .thenComparing(WorkerLoad::workerId, Comparator.reverseOrder());

    WorkerLoad {
        partitions = List.copyOf(partitions);
    }

    WorkerLoad(String workerId, int slots, List<Integer> partitions, int listed, int finished, int sent) {
        this(workerId, slots, partitions, listed, finished, sent, null, 0, false);
    }

    int taken() {
        return listed - finished + sent + reserved;
    }

    /**
     * For the choice between workers, so a thread that did not end yet counts too. It can end before the check comes that a
     * slot is kept for, so the two count as one. Below zero when more was sent than it takes: a {@code /fix} and a manual run
     * do not wait.
     */
    int room() {
        return slots - (listed - finished) - sent - Math.max(finished, reserved);
    }

    int free() {
        return Math.max(0, slots - taken());
    }

    /** One more command is on its way to it. */
    WorkerLoad withOneMore() {
        return new WorkerLoad(workerId, slots, partitions, listed, finished, sent + 1, host, reserved, makesImages);
    }

    SlotNeeds.Taker taker() {
        return new SlotNeeds.Taker(host, makesImages);
    }

    RunTarget target(String commandId) {
        return partitions.isEmpty() ? RunTarget.BY_KEY
                : new RunTarget(workerId, partitions.get(Math.floorMod(commandId.hashCode(), partitions.size())));
    }
}
