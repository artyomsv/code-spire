package dev.codespire.orchestrator.work;

import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * One row's turn in a pass of {@link FactoryQueue}. The pass picked the row with the counts it read at its start, and
 * another orchestrator may have sent work since then.
 *
 * @param attemptId    the key of the row
 * @param isStillFirst whether the row still goes first with these slots in use by each repository. The claim asks it
 *                     with the counts it read under the lock
 */
record FactoryTurn(UUID attemptId, Predicate<Map<UUID, Integer>> isStillFirst) {
}
