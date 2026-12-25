package dev.codespire.orchestrator.work;

import java.util.UUID;
import java.util.function.Predicate;

/**
 * One row's turn in a pass of {@link FactoryQueue}. The pass picked the row with the counts and the rows it read at its
 * start. Since then another orchestrator may have sent work, and a build may have ended whose check now waits.
 *
 * @param attemptId    the key of the row
 * @param isStillFirst whether the row still goes first in the queue as it is now. The claim asks it with what it read
 *                     under the lock
 * @param partitions   how many partitions the topic has. Asked before the claim, because the broker may take its time
 */
record FactoryTurn(UUID attemptId, Predicate<FactoryQueueView.Found> isStillFirst, KnownPartitions partitions) {
}
