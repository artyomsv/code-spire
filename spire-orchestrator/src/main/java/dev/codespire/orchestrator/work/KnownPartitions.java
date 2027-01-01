package dev.codespire.orchestrator.work;

import dev.codespire.orchestrator.factory.RunTarget;

/**
 * How many partitions {@code cs.run-commands} has, as the broker said just before a command was given a place. A worker's own
 * list can be older than the topic: one that was made again with fewer partitions has no place for a command any more.
 *
 * @param count 0 when the broker did not say
 */
record KnownPartitions(int count) {

    static final KnownPartitions UNKNOWN = new KnownPartitions(0);

    boolean isKnown() {
        return count > 0;
    }

    boolean has(int partition) {
        return partition < count;
    }

    /** Where a command goes that starts from no other build. */
    RunTarget target(FactorySlots.Usage usage, String commandId) {
        return target(usage, SlotNeeds.ANY, commandId);
    }

    /**
     * The partition is named also when no worker is chosen: the producer's own number of partitions is up to five minutes
     * old, and its choice from the key could fall on one that is gone. By its key only when the broker did not say.
     *
     * <p>Both let any worker have the command, so they are for a command that each worker which takes builds can take.
     *
     * @param needs which workers can take the command
     */
    RunTarget target(FactorySlots.Usage usage, SlotNeeds needs, String commandId) {
        RunTarget chosen = isKnown() ? usage.target(needs, commandId) : RunTarget.BY_KEY;
        if (chosen.partition() != null) {
            return chosen;
        }
        if (!usage.isTakenByAll(needs)) {
            throw new NoRoomOnItsHost();
        }
        return isKnown() ? new RunTarget(null, Math.floorMod(commandId.hashCode(), count)) : RunTarget.BY_KEY;
    }
}
