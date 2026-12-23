package dev.codespire.orchestrator.work;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * The order in which waiting factory work gets the free slots. It reads no database, so the queue on the screen is the
 * order that is used.
 *
 * <p>One row at a time: the lowest rank first, then the repository with the fewest runs in use, then the oldest row.
 * Each picked row counts as in use for the next pick, so two free slots do not both go to one repository. A row
 * moves up one rank for each {@link #RANK_STEP} it has waited, without a limit, so nothing waits for ever.
 */
public final class FactoryOrder {

    /** The wait that moves a row up one rank. */
    static final Duration RANK_STEP = Duration.ofMinutes(30);

    private FactoryOrder() {
    }

    /** What waits, the first to go first. The declared order is the rank. */
    public enum Kind {
        /** The check of a finished build. */
        CHECK,
        /** A later plan step, a retry, a land fix or a review fix: a build of an item that had one already. */
        CONTINUATION,
        /** The first build of an item. */
        FIRST_BUILD,
        /** A specification or a plan. */
        DRAFT
    }

    /** One waiting row. {@code attemptId} is the key of its effect row. */
    public record Pending(Kind kind, UUID attemptId, UUID repositoryId, Instant createdAt) {
    }

    public static List<Pending> of(Collection<Pending> pendingRows, Map<UUID, Integer> inUseByRepository, Instant now) {
        Map<UUID, Integer> inUse = new HashMap<>(inUseByRepository);
        List<Pending> left = new ArrayList<>(pendingRows);
        List<Pending> order = new ArrayList<>(left.size());
        Comparator<Pending> first = Comparator.<Pending>comparingLong(row -> rank(row, now))
                .thenComparingInt(row -> inUse.getOrDefault(row.repositoryId(), 0))
                .thenComparing(Pending::createdAt)
                // Two rows of one moment: any fixed order will do, but it must be the same one in every pass.
                .thenComparing(Pending::attemptId);
        while (!left.isEmpty()) {
            Pending next = left.stream().min(first).orElseThrow();
            left.remove(next);
            order.add(next);
            inUse.merge(next.repositoryId(), 1, Integer::sum);
        }
        return order;
    }

    private static long rank(Pending row, Instant now) {
        return row.kind().ordinal() - Duration.between(row.createdAt(), now).dividedBy(RANK_STEP);
    }
}
