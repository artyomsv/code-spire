package dev.codespire.kafka;

import io.quarkus.scheduler.Scheduled;
import io.smallrye.reactive.messaging.kafka.KafkaClientService;
import io.smallrye.reactive.messaging.kafka.KafkaConsumer;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Instance;
import jakarta.inject.Inject;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jboss.logging.Logger;

@ApplicationScoped
public class FetchMonitor {
    public interface Observer {
        FetchRecovery.Observations forReader(String channel, org.apache.kafka.clients.consumer.Consumer<?, ?> client);
    }

    /** Only the run worker intentionally retires readers while the service stays up. */
    public interface Drain {
        boolean hasLeft(String channel);

        boolean refreshIfActive(String channel, Runnable seek);
    }

    private static final Logger LOG = Logger.getLogger(FetchMonitor.class);

    @Inject KafkaClientService clients;
    @Inject Instance<Drain> drain;
    @Inject @jakarta.enterprise.inject.Any Instance<Observer> observer;

    private static final class Watch {
        final AtomicBoolean pending = new AtomicBoolean();
        final FetchRecovery recovery = new FetchRecovery();
    }

    private final Map<KafkaConsumer<?, ?>, Watch> readers = new HashMap<>();

    @Scheduled(every = "5s", concurrentExecution = Scheduled.ConcurrentExecution.SKIP)
    void check() {
        var active = new HashSet<KafkaConsumer<?, ?>>();
        for (String channel : clients.getConsumerChannels()) {
            if (left(channel)) {
                continue;
            }
            for (var reader : clients.getConsumers(channel)) {
                active.add(reader);
                schedule(channel, reader, readers.computeIfAbsent(reader, ignored -> new Watch()));
            }
        }
        readers.keySet().retainAll(active);
    }

    private boolean left(String channel) {
        return drain.isResolvable() && drain.get().hasLeft(channel);
    }

    private void schedule(String channel, KafkaConsumer<?, ?> reader, Watch watch) {
        if (!watch.pending.compareAndSet(false, true)) {
            return;
        }
        try {
            reader.runOnPollingThread(client -> {
                if (left(channel)) {
                    return;
                }
                var observations = observer.isResolvable()
                        ? observer.get().forReader(channel, client) : FetchRecovery.NONE;
                // An absent interceptor cannot confirm readability or outstanding work.
                if (observations == FetchRecovery.NONE) {
                    return;
                }
                int count = watch.recovery.sample(client, System.nanoTime(), () -> left(channel), observations);
                if (count > 0) {
                    LOG.warnf("Kafka channel %s refreshed %d stationary fetch positions", channel, count);
                }
            }).subscribe().with(done -> watch.pending.set(false), failure -> failed(channel, watch, failure));
        } catch (RuntimeException closed) {
            failed(channel, watch, closed);
        }
    }

    private void failed(String channel, Watch watch, Throwable failure) {
        watch.pending.set(false);
        LOG.debugf("Kafka sample unavailable for %s (%s)", channel, failure.getClass().getSimpleName());
    }
}
