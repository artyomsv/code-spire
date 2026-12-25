package dev.codespire.orchestrator.factory;

/**
 * Where a command of the build lane goes: to one partition of {@code cs.run-commands}.
 *
 * @param workerId  the worker the command is meant for, or null when none was chosen and any worker may take it
 * @param partition one that the topic has: a partition that this worker reads, or any when no worker was chosen. Null when
 *                  the broker did not say what it has: the producer then picks one from the key, and no worker is chosen
 */
public record RunTarget(String workerId, Integer partition) {

    /** No worker is chosen: the producer picks the partition from the record's key. */
    public static final RunTarget BY_KEY = new RunTarget(null, null);
}
