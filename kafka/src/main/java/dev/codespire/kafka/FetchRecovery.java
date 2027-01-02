package dev.codespire.kafka;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.BooleanSupplier;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.TopicPartition;

/** One per reader. All observations and actions run between polls on its owning thread. */
public final class FetchRecovery {
    public interface Observations {
        default void ownership(Set<TopicPartition> assigned, boolean changed) {}
        default boolean busy(TopicPartition partition) { return false; }
        default void active(Set<TopicPartition> partitions) {}
        default void positions(Map<TopicPartition, Long> gaps) {}
        default long assignmentVersion() { return 0; }
        default boolean refresh(TopicPartition partition, Runnable seek) {
            seek.run();
            return true;
        }
    }

    static final Observations NONE = new Observations() {};
    private static final long WAIT = Duration.ofSeconds(10).toNanos();
    private static final Duration LOOKUP = Duration.ofMillis(250);

    private record Waiting(long position, long since, boolean refreshed) {}

    private final Map<TopicPartition, Waiting> waiting = new HashMap<>();
    private long version;
    private int generation = -1;
    private String member = "";

    /** Return the number of fetch positions refreshed. Never change a group offset or acknowledge a record. */
    public int sample(Consumer<?, ?> reader, long now, BooleanSupplier left) {
        return sample(reader, now, left, NONE);
    }

    public int sample(Consumer<?, ?> reader, long now, BooleanSupplier left, Observations observations) {
        if (left.getAsBoolean()) {
            observations.ownership(Set.of(), true);
            waiting.clear();
            return 0;
        }
        var group = reader.groupMetadata();
        long current = observations.assignmentVersion();
        boolean changed = current != version || group.generationId() != generation || !member.equals(group.memberId());
        version = current;
        if (changed) {
            waiting.clear();
            generation = group.generationId();
            member = group.memberId();
        }
        var active = new HashSet<>(reader.assignment());
        if (generation < 0) {
            active.clear();
        }
        observations.ownership(Set.copyOf(active), changed);
        active.removeAll(reader.paused());
        active.removeIf(observations::busy);
        observations.active(Set.copyOf(active));
        waiting.keySet().retainAll(active);
        if (generation < 0 || active.isEmpty()) {
            waiting.clear();
            return 0;
        }

        var ends = reader.endOffsets(active, LOOKUP);
        Map<TopicPartition, Long> gaps = new HashMap<>();
        for (var partition : active) {
            long position = reader.position(partition, Duration.ZERO);
            if (position >= ends.get(partition)) {
                waiting.remove(partition);
                continue;
            }
            gaps.put(partition, position);
        }
        if (left.getAsBoolean() || current != observations.assignmentVersion()) {
            return 0;
        }
        observations.positions(Map.copyOf(gaps));
        int refreshed = 0;
        for (var entry : gaps.entrySet()) {
            var partition = entry.getKey();
            long position = entry.getValue();
            var previous = waiting.get(partition);
            if (previous == null || previous.position != position) {
                waiting.put(partition, new Waiting(position, now, false));
                continue;
            }
            if (previous.refreshed || now - previous.since < WAIT) {
                continue;
            }
            // An offset already handed to SmallRye can still be in its queue or in a handler.
            // Seeking to the commit would replay those records underneath the acknowledgement tracker.
            // The long overload re-establishes the next fetch without carrying forward an old epoch.
            if (left.getAsBoolean()) {
                break;
            }
            if (current != observations.assignmentVersion()
                    || !observations.refresh(partition, () -> reader.seek(partition, position))) {
                continue;
            }
            waiting.put(partition, new Waiting(position, previous.since, true));
            refreshed++;
        }
        return refreshed;
    }
}
