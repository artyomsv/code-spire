package dev.codespire.kafka;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.consumer.ConsumerInterceptor;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.clients.consumer.OffsetAndMetadata;
import org.apache.kafka.common.TopicPartition;
import org.jboss.logging.Logger;

/** One Kafka interceptor per physical reader. Never retain a key, value or header. */
public class DeliveryTracker implements ConsumerInterceptor<Object, Object>, FetchRecovery.Observations {
    private static final Logger LOG = Logger.getLogger(DeliveryTracker.class);
    static final Map<String, DeliveryTracker> READERS = new ConcurrentHashMap<>();

    private final Map<TopicPartition, Long> outstanding = new HashMap<>();
    private final Map<TopicPartition, Candidate> gaps = new HashMap<>();
    private final LongSupplier clock;
    private final Probe probe;

    interface Probe {
        void check(Map<String, Object> settings, Map<TopicPartition, Candidate> gaps, ReadableRecords.Result result);
    }

    private String id;
    private String channel;
    private Map<String, Object> config;
    private boolean probing;
    private boolean closed;
    private long version;
    private FetchMonitor.Drain drain;

    // Identity is the callback token. Even a reassignment at the same offset gets a fresh one.
    static final class Candidate {
        final long position;
        Long since;

        Candidate(long position) {
            this.position = position;
        }
    }

    public DeliveryTracker() {
        this(System::nanoTime);
    }

    DeliveryTracker(LongSupplier clock) {
        this(clock, ReadableRecords::check);
    }

    DeliveryTracker(LongSupplier clock, Probe probe) {
        this.clock = clock;
        this.probe = probe;
    }

    @Override
    public void configure(Map<String, ?> properties) {
        id = properties.get(ConsumerConfig.CLIENT_ID_CONFIG).toString();
        config = ReadableRecords.settings(properties);
        READERS.put(id, this);
    }

    public static DeliveryTracker find(Consumer<?, ?> client) {
        for (var metric : client.metrics().keySet()) {
            var id = metric.tags().get("client-id");
            var tracker = id == null ? null : READERS.get(id);
            if (tracker != null) {
                return tracker;
            }
        }
        return null;
    }

    synchronized void channel(String name, FetchMonitor.Drain drain) {
        channel = name;
        this.drain = drain;
    }

    private boolean retired() {
        return closed || (drain != null && drain.hasLeft(channel));
    }

    /** Called between polls, even if a partition comes back before the next scheduled sample. */
    public synchronized void reassigned(Collection<TopicPartition> partitions) {
        version++;
        gaps.clear();
        partitions.forEach(outstanding::remove);
    }

    @Override
    public synchronized long assignmentVersion() {
        return version;
    }

    @Override
    public synchronized ConsumerRecords<Object, Object> onConsume(ConsumerRecords<Object, Object> records) {
        for (var partition : records.partitions()) {
            var batch = records.records(partition);
            if (!batch.isEmpty()) {
                gaps.remove(partition);
                outstanding.put(partition, batch.getLast().offset());
            }
        }
        return records;
    }

    @Override
    public synchronized void onCommit(Map<TopicPartition, OffsetAndMetadata> offsets) {
        // Throttled commits bound the records still buffered or awaiting acknowledgement.
        // A commit alone never clears or advances a stall timer.
        offsets.forEach((partition, offset) ->
                outstanding.computeIfPresent(partition, (key, last) -> offset.offset() > last ? null : last));
    }

    @Override
    public synchronized void ownership(Set<TopicPartition> assigned, boolean changed) {
        outstanding.keySet().retainAll(assigned);
        if (changed) {
            gaps.clear();
        }
        active(assigned);
    }

    @Override
    public synchronized boolean busy(TopicPartition partition) {
        return outstanding.containsKey(partition);
    }

    @Override
    public synchronized boolean refresh(TopicPartition partition, Runnable seek) {
        var gap = gaps.get(partition);
        if (retired() || gap == null || gap.since == null) {
            return false;
        }
        if (drain != null) {
            return drain.refreshIfActive(channel, seek);
        }
        seek.run();
        return true;
    }

    @Override
    public synchronized void active(Set<TopicPartition> partitions) {
        gaps.keySet().retainAll(partitions);
    }

    @Override
    public synchronized void positions(Map<TopicPartition, Long> positions) {
        if (retired()) {
            return;
        }
        var snapshot = update(positions);
        if (probing || snapshot.isEmpty()) {
            return;
        }
        probing = true;
        Thread.startVirtualThread(() -> {
            try {
                synchronized (this) {
                    if (retired() || !gaps.entrySet().containsAll(snapshot.entrySet())) {
                        return;
                    }
                }
                probe.check(config, snapshot, this::confirmed);
            } catch (RuntimeException unavailable) {
                // Unknown is neither delivery nor evidence that the backlog disappeared.
                LOG.debug("Kafka availability sample unavailable");
            } finally {
                synchronized (this) {
                    probing = false;
                }
            }
        });
    }

    synchronized Map<TopicPartition, Candidate> update(Map<TopicPartition, Long> positions) {
        active(positions.keySet());
        positions.forEach((partition, position) -> gaps.compute(partition, (key, old) ->
                old != null && old.position == position ? old : new Candidate(position)));
        return Map.copyOf(gaps);
    }

    synchronized void confirmed(TopicPartition partition, Candidate candidate, boolean readable) {
        if (retired() || gaps.get(partition) != candidate) {
            return;
        }
        if (!readable) {
            gaps.remove(partition);
        } else if (candidate.since == null) {
            candidate.since = clock.getAsLong();
        }
    }

    synchronized void stalls(Map<String, Long> result) {
        if (retired()) {
            return;
        }
        long now = clock.getAsLong();
        gaps.forEach((partition, candidate) -> {
            if (candidate.since != null && now - candidate.since >= BacklogHealth.TIMEOUT) {
                result.merge(channel + "/" + partition.partition(), (now - candidate.since) / 1_000_000_000L, Math::max);
            }
        });
    }

    @Override
    public synchronized void close() {
        gaps.clear();
        closed = true;
        outstanding.clear();
        READERS.remove(id, this);
    }
}
