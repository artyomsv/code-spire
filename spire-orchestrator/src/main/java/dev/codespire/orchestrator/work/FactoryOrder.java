package dev.codespire.orchestrator.work;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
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
 * row of each is compared. Those first rows are kept sorted, and a row that takes a slot moves only its own repository:
 * the screens and the passes make the whole order again and again, so its cost must not be rows times repositories.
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

    /**
     * One waiting row of the item {@code workItemId}. {@code attemptId} is the key of its effect row. {@code place} says which
     * hosts can read the build that it checks or goes on from ({@link dev.codespire.contract.store.HostPlace}); null for any.
     */
    public record Pending(Kind kind, UUID attemptId, String workItemId, UUID repositoryId, Instant createdAt, String place) {

        Pending(Kind kind, UUID attemptId, String workItemId, UUID repositoryId, Instant createdAt) {
            this(kind, attemptId, workItemId, repositoryId, createdAt, null);
        }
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

    /** The first row of each queue, sorted with {@link #inUse}: take a repository's row out before its count changes. */
    private final TreeSet<Ranked> heads;

    /** The rows that {@link #next()} gave. */
    private final Set<UUID> given = new HashSet<>();

    FactoryOrder(Collection<Pending> pendingRows, Map<UUID, Integer> inUseByRepository, Instant now) {
        inUse = new HashMap<>(inUseByRepository);
        pendingRows.stream().map(row -> new Ranked(row, rank(row, now)))
                .sorted(Comparator.comparingLong(Ranked::rank).thenComparing(Ranked::createdAt).thenComparing(Ranked::attemptId))
                .forEach(ranked -> queues.computeIfAbsent(ranked.row().repositoryId(), repository -> new ArrayDeque<>()).add(ranked));
        heads = new TreeSet<>(firstToGo(inUse));
        queues.values().forEach(queue -> heads.add(queue.getFirst()));
    }

    /**
     * The whole order, for a caller that only shows it: the place of a row in the list is its place in the queue. Each
     * row counts as sent for the rows behind it, which is what happens when every one of them can be sent.
     *
     * @param pendingRows       every waiting row, with no limit ({@link FactoryQueueRows#pending()}); a part of them
     *                          gives a part of the order, with wrong places
     * @param inUseByRepository the slots in use now, and
     * @param now               the moment they were counted, both from one {@link FactoryQueueView.Found}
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
        Ranked first = heads.pollFirst();
        if (first == null) {
            return Optional.empty();
        }
        Deque<Ranked> queue = queues.get(first.row().repositoryId());
        queue.removeFirst();
        if (queue.isEmpty()) {
            queues.remove(first.row().repositoryId());
        } else {
            heads.add(queue.getFirst());
        }
        given.add(first.attemptId());
        return Optional.of(first.row());
    }

    /**
     * Whether the row that {@link #next()} gave goes before every row that waits now. A row this order had already given and that was tried
     * does not count: it could not be sent, and it must not hold back the ones behind it. Nor does one whose build no host with a
     * free slot can read: it takes none of the slots that are free, however long it waits. Every other one counts, a
     * row that came or whose time came after this order was made included. All of them are ranked with the time of
     * {@code found}: a row can move up while a pass is sending.
     *
     * @param found the counts and the waiting rows, read later than the ones this order was made with
     */
    boolean isStillFirst(Pending row, FactoryQueueView.Found found) {
        Comparator<Ranked> firstToGo = firstToGo(found.usage().byRepository());
        Instant now = found.usage().now();
        Ranked taken = new Ranked(row, rank(row, now));
        return found.pending().stream().filter(other -> !given.contains(other.attemptId()) && found.usage().free(other.place()) > 0)
                .map(other -> new Ranked(other, rank(other, now)))
                .noneMatch(other -> firstToGo.compare(other, taken) < 0);
    }

    /**
     * The row that {@link #next()} gave was not tried, because no host with a free slot could read its build. When such a host
     * has one again, the row counts for {@link #isStillFirst}. Not for a row whose claim was tried: that one can fail while its
     * host has room, and would hold back every row behind it.
     */
    void passedBy(Pending row) {
        given.remove(row.attemptId());
    }

    /** The row took a slot, so its repository has one more in use. */
    void holds(Pending row) {
        Deque<Ranked> queue = queues.get(row.repositoryId());
        if (queue != null) {
            heads.remove(queue.getFirst());
        }
        inUse.merge(row.repositoryId(), 1, Integer::sum);
        if (queue != null) {
            heads.add(queue.getFirst());
        }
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
