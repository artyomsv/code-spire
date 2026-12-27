package dev.codespire.orchestrator.work;

import java.util.UUID;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * One row's turn in a pass of {@link FactoryQueue}. The pass picked the row with the counts and the rows it read at its
 * start. Since then another orchestrator may have sent work, and a build may have ended whose check now waits.
 *
 * @param attemptId    the key of the row
 * @param isStillFirst whether the row still goes first in the queue as it is now. The claim asks it with what it read
 *                     under the lock
 * @param topic        asks how many partitions the topic has ({@link WorkTopic#forOnePass}). Ask it after the reads of the
 *                     tracker and the forge, directly before the transaction of the claim, and never inside it
 * @param place        the hosts that can read the build which the row checks or goes on from
 *                     ({@link dev.codespire.contract.store.HostPlace}), or null for any
 */
record FactoryTurn(UUID attemptId, Predicate<FactoryQueueView.Found> isStillFirst, Supplier<KnownPartitions> topic, String place) {

    FactoryTurn(UUID attemptId, Predicate<FactoryQueueView.Found> isStillFirst, Supplier<KnownPartitions> topic) {
        this(attemptId, isStillFirst, topic, null);
    }

    FactoryTurn at(String known) {
        return new FactoryTurn(attemptId, isStillFirst, topic, known);
    }
}
