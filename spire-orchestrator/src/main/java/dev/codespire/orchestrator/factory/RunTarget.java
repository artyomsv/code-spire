package dev.codespire.orchestrator.factory;

/**
 * Where a command of the build lane goes: to a partition of {@code cs.run-commands} that one run worker reads.
 *
 * @param workerId  the worker the command is meant for, or null when it goes by its key to any worker
 * @param partition one of the partitions that this worker reads, or null with the same meaning
 */
public record RunTarget(String workerId, Integer partition) {

    /** No worker is chosen: the producer picks the partition from the record's key. */
    public static final RunTarget BY_KEY = new RunTarget(null, null);

    public RunTarget {
        if ((workerId == null) != (partition == null)) {
            throw new IllegalArgumentException("A worker and its partition belong together");
        }
    }
}
