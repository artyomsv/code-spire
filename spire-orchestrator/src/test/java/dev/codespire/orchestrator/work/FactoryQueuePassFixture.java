package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.orchestrator.work.FactoryOrder.Kind;
import dev.codespire.orchestrator.work.FactoryOrder.Pending;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** A pass with fake queue rows and dispatchers. */
abstract class FactoryQueuePassFixture {

    static final Instant NOW = Instant.EPOCH.plus(Duration.ofDays(1));
    static final UUID A = new UUID(0, 1);
    static final UUID B = new UUID(0, 2);

    final List<Pending> pending = new ArrayList<>();
    final List<UUID> withoutCommands = new ArrayList<>();
    /** Every row the pass tried to send, in order. */
    final List<UUID> tried = new ArrayList<>();
    /** The rows that took a slot. */
    final List<UUID> sent = new ArrayList<>();
    /** What a claim counts under the lock. */
    final Map<UUID, Integer> countsOfTheClaim = new HashMap<>();
    /** Every check the pass only refused or answered. */
    final List<UUID> settled = new ArrayList<>();
    final Set<UUID> notClaimed = new HashSet<>();
    final Set<UUID> failing = new HashSet<>();
    /** The rows whose claim finds that the slot is gone. */
    final Set<UUID> withoutSlot = new HashSet<>();
    /** The rows that several passes sent, in order. */
    final List<UUID> order = new ArrayList<>();
    int capacity = 1;
    private boolean isRearmed;
    boolean isRearmBroken;
    /** What the pass gave to the notices before it sent anything, and how many rows it had sent when it told them. */
    final List<UUID> found = new ArrayList<>();
    Integer sentWhenTold;
    private int made;

    UUID waits(Kind kind, UUID repository, int minutes) {
        UUID attempt = new UUID(1, ++made);
        pending.add(new Pending(kind, attempt, "TEST-item-" + made, repository, NOW.minus(Duration.ofMinutes(minutes))));
        return attempt;
    }

    private boolean send(FactoryTurn turn) {
        UUID attempt = turn.attemptId();
        assertTrue(isRearmed, "a run that is proven never to have started is put back before the pass looks");
        tried.add(attempt);
        if (failing.contains(attempt)) {
            throw new IllegalStateException("TEST failure");
        }
        if (notClaimed.contains(attempt)) {
            return false;
        }
        if (withoutSlot.contains(attempt) || !turn.isStillFirst().test(new FactoryQueueView.Found(new FactorySlots.Usage(true, capacity, 0, countsOfTheClaim, NOW), pending))) {
            throw new NoFreeSlot();
        }
        sent.add(attempt);
        pending.stream().filter(row -> attempt.equals(row.attemptId())).forEach(row -> countsOfTheClaim.merge(row.repositoryId(), 1, Integer::sum));
        return true;
    }

    private void settle(UUID check) {
        settled.add(check);
        if (failing.contains(check)) {
            throw new IllegalStateException("TEST failure");
        }
    }

    void pass() {
        FactoryQueue queue = new FactoryQueue();
        queue.topic = TestTopics.of(KnownPartitions.UNKNOWN);
        // Each fake overrides every method that a pass reaches; the real ones open a database.
        queue.rows = new FactoryQueueRows() {
            @Override void rearmNeverRan() {
                if (isRearmBroken) {
                    throw new IllegalStateException("TEST failure");
                }
                isRearmed = true;
            }
            @Override List<UUID> checksWithoutCommands() { return withoutCommands; }
        };
        queue.starts = new WorkStarts() { @Override void fill() { } };
        queue.hostWait = new WorkHostWait() { @Override void pass(FactoryQueueView.Found found) { } };
        queue.view = new FactoryQueueView() {
            @Override public Found find() {
                assertTrue(settled.containsAll(withoutCommands));
                return new Found(new FactorySlots.Usage(true, capacity, 0, Map.of(), NOW), pending);
            }
        };
        queue.checks = new WorkVerifyDispatcher() {
            @Override public boolean dispatch(FactoryTurn turn) { return send(turn); }
            @Override void settle(UUID attempt, FactorySlots.Usage usage) {
                assertEquals(withoutCommands.contains(attempt), usage == null);
                FactoryQueuePassFixture.this.settle(attempt);
            }
        };
        queue.builds = new WorkRunDispatcher() { @Override public boolean dispatch(FactoryTurn turn) { return send(turn); } };
        queue.drafts = new WorkPrepareDispatcher() { @Override public boolean dispatch(FactoryTurn turn) { return send(turn); } };
        queue.notices = notices();
        queue.pass();
    }

    private FactoryQueueNotices notices() {
        return new FactoryQueueNotices() {
            @Override synchronized void found(FactorySlots.Usage usage, Collection<Pending> rows) {
                assertEquals(List.of(), sent, "a pass says what it found before it changes it");
                rows.forEach(row -> found.add(row.attemptId()));
            }
            @Override synchronized void tell() { sentWhenTold = sent.size(); }
        };
    }
}
