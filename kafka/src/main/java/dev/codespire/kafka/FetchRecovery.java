package dev.codespire.kafka;

import java.time.Duration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.function.BooleanSupplier;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.TopicPartition;

/** One per reader. All observations and actions run between polls on its owning thread. */
public final class FetchRecovery {
    private static final long WAIT = Duration.ofSeconds(10).toNanos();
    private static final Duration LOOKUP = Duration.ofMillis(250);

    private record Waiting(long position, long since, boolean refreshed) {}

    private final Map<TopicPartition, Waiting> waiting = new HashMap<>();
    private int generation = -1;
    private String member = "";

    /** Return the number of fetch positions refreshed. Never change a group offset or acknowledge a record. */
    public int sample(Consumer<?, ?> reader, long now, BooleanSupplier left) {
        if (left.getAsBoolean()) {
            waiting.clear();
            return 0;
        }
        var group = reader.groupMetadata();
        if (group.generationId() != generation || !member.equals(group.memberId())) {
            waiting.clear();
            generation = group.generationId();
            member = group.memberId();
        }
        var active = new HashSet<>(reader.assignment());
        active.removeAll(reader.paused());
        waiting.keySet().retainAll(active);
        if (generation < 0 || active.isEmpty()) {
            waiting.clear();
            return 0;
        }

        var ends = reader.endOffsets(active, LOOKUP);
        int refreshed = 0;
        for (var partition : active) {
            long position = reader.position(partition, Duration.ZERO);
            if (position >= ends.get(partition)) {
                waiting.remove(partition);
                continue;
            }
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
            reader.seek(partition, position);
            waiting.put(partition, new Waiting(position, previous.since, true));
            refreshed++;
        }
        return refreshed;
    }
}
