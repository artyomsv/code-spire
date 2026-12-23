package dev.codespire.orchestrator.work;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The order in which waiting factory work gets the free slots. It reads no database, so the queue on the screen is the
 * order that is used.
 *
 * <p>One row at a time: the lowest rank first, then the repository with the fewest runs in use, then the oldest row. A
 * row moves up one rank for each {@link #RANK_STEP} it has waited, without a limit, so nothing waits for ever.
 *
 * <p>Two ways to use it. {@link FactoryQueue} takes the {@link #next()} row, tries to send it, and calls {@link #holds}
 * only when the row really took a slot: a row that could not be sent costs its repository nothing. A caller that only
 * shows the order calls {@link #of}.
 *
 * <p>The rows of one repository never change places, so each repository has its own sorted queue and only the first
 * row of each is compared.
 */
public final class FactoryOrder {

    /** The wait that moves a row up one rank. */
    static final Duration RANK_STEP = Duration.ofMinutes(30);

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

    /** One waiting row of the item {@code workItemId}. {@code attemptId} is the key of its effect row. */
    public record Pending(Kind kind, UUID attemptId, String workItemId, UUID repositoryId, Instant createdAt) {
    }

    /** The rank is computed once: it holds for the whole order, which is made at one moment. */
    private record Ranked(Pending row, long rank) {

        Instant createdAt() {
            return row.createdAt();
        }

        /** Two rows of one moment: any fixed order will do, but it must be the same one in every pass. */
        UUID attemptId() {
            return row.attemptId();
        }
    }

    private final Map<UUID, Deque<Ranked>> queues = new HashMap<>();

    private final Map<UUID, Integer> inUse;

    private final Instant now;

    FactoryOrder(Collection<Pending> pendingRows, Map<UUID, Integer> inUseByRepository, Instant now) {
        this.now = now;
        inUse = new HashMap<>(inUseByRepository);
        pendingRows.stream().map(row -> new Ranked(row, rank(row, now)))
                .sorted(Comparator.comparingLong(Ranked::rank).thenComparing(Ranked::createdAt).thenComparing(Ranked::attemptId))
                .forEach(ranked -> queues.computeIfAbsent(ranked.row().repositoryId(), repository -> new ArrayDeque<>()).add(ranked));
    }

    /**
     * The whole order, for a caller that only shows it: the place of a row in the list is its place in the queue. Each
     * row counts as sent for the rows behind it, which is what happens when every one of them can be sent.
     *
     * @param pendingRows       every waiting row, with no limit ({@link FactoryQueueRows#pending()}); a part of them
     *                          gives a part of the order, with wrong places
     * @param inUseByRepository the slots in use now, and
     * @param now               the moment they were counted, both from one {@link FactorySlots#usage()}
     */
    public static List<Pending> of(Collection<Pending> pendingRows, Map<UUID, Integer> inUseByRepository, Instant now) {
        FactoryOrder order = new FactoryOrder(pendingRows, inUseByRepository, now);
        List<Pending> all = new ArrayList<>(pendingRows.size());
        for (Optional<Pending> next = order.next(); next.isPresent(); next = order.next()) {
            all.add(next.get());
            order.holds(next.get());
        }
        return all;
    }

    /** Takes the row that goes first now, or nothing when no row is left. */
    Optional<Pending> next() {
        Optional<Deque<Ranked>> first = queues.values().stream().min(Comparator.comparing(Deque::getFirst, firstToGo(inUse)));
        if (first.isEmpty()) {
            return Optional.empty();
        }
        Pending row = first.get().removeFirst().row();
        if (first.get().isEmpty()) {
            queues.remove(row.repositoryId());
        }
        return Optional.of(row);
    }

    /**
     * Whether the row that {@link #next()} gave would be given again with other counts.
     *
     * @param counts the slots in use by each repository, read later than the ones this order was made with
     */
    boolean isStillFirst(Pending row, Map<UUID, Integer> counts) {
        Comparator<Ranked> firstToGo = firstToGo(counts);
        Ranked taken = new Ranked(row, rank(row, now));
        return queues.values().stream().map(Deque::getFirst).noneMatch(head -> firstToGo.compare(head, taken) < 0);
    }

    /** The row took a slot, so its repository has one more in use. */
    void holds(Pending row) {
        inUse.merge(row.repositoryId(), 1, Integer::sum);
    }

    /** The rows nobody took, in no order. */
    List<Pending> left() {
        return queues.values().stream().flatMap(Deque::stream).map(Ranked::row).toList();
    }

    private static Comparator<Ranked> firstToGo(Map<UUID, Integer> counts) {
        return Comparator.comparingLong(Ranked::rank)
                .thenComparingInt(head -> counts.getOrDefault(head.row().repositoryId(), 0))
                .thenComparing(Ranked::createdAt).thenComparing(Ranked::attemptId);
    }

    private static long rank(Pending row, Instant now) {
        return row.kind().ordinal() - Duration.between(row.createdAt(), now).dividedBy(RANK_STEP);
    }
}
