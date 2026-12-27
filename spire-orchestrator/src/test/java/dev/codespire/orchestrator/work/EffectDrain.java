package dev.codespire.orchestrator.work;

import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * Sends every waiting row of some kinds, the oldest first, and leaves the other kinds alone. The tests of one step use
 * it, so that a pass of the whole queue does not also start the next step. The order and the slots have their own
 * tests, on the real {@link FactoryQueue}.
 */
final class EffectDrain {

    private final FactoryQueueRows rows;
    private final Set<FactoryOrder.Kind> kinds;
    private final Predicate<UUID> dispatch;

    private EffectDrain(FactoryQueueRows rows, Set<FactoryOrder.Kind> kinds, Predicate<UUID> dispatch) {
        this.rows = rows;
        this.kinds = kinds;
        this.dispatch = dispatch;
    }

    static EffectDrain ofBuilds(FactoryQueueRows rows, WorkRunDispatcher builds) {
        return new EffectDrain(rows, Set.of(FactoryOrder.Kind.FIRST_BUILD, FactoryOrder.Kind.CONTINUATION), attempt -> builds.dispatch(turn(attempt)));
    }

    static EffectDrain ofChecks(FactoryQueueRows rows, WorkVerifyDispatcher checks) {
        return new EffectDrain(rows, Set.of(FactoryOrder.Kind.CHECK), attempt -> checks.dispatch(turn(attempt)));
    }

    static EffectDrain ofDrafts(FactoryQueueRows rows, WorkPrepareDispatcher drafts) {
        return new EffectDrain(rows, Set.of(FactoryOrder.Kind.DRAFT), attempt -> drafts.dispatch(turn(attempt)));
    }

    /** The row goes first, whatever the counts are. */
    static FactoryTurn turn(UUID attempt) {
        return new FactoryTurn(attempt, counts -> true, () -> new KnownPartitions(WorkPreparedFixture.PARTITIONS));
    }

    void drain() {
        rows.rearmNeverRan();
        if (kinds.contains(FactoryOrder.Kind.CHECK)) {
            rows.checksWithoutCommands().forEach(dispatch::test);
        }
        List<FactoryOrder.Pending> waiting = rows.pending().stream().filter(row -> kinds.contains(row.kind()))
                .sorted(Comparator.comparing(FactoryOrder.Pending::createdAt)).toList();
        waiting.forEach(row -> dispatch.test(row.attemptId()));
    }

    boolean dispatch(UUID attempt) {
        return dispatch.test(attempt);
    }
}
