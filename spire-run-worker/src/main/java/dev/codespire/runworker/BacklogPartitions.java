package dev.codespire.runworker;

import dev.codespire.kafka.DeliveryTracker;
import io.quarkus.arc.Unremovable;
import io.smallrye.common.annotation.Identifier;
import io.smallrye.reactive.messaging.kafka.KafkaConsumerRebalanceListener;
import jakarta.enterprise.context.ApplicationScoped;
import java.util.Collection;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.TopicPartition;
import org.jboss.logging.Logger;

/** Invalidate even a revoke and return of the same offset between two samples. */
@ApplicationScoped
@Unremovable
@Identifier("run-backlog")
public class BacklogPartitions implements KafkaConsumerRebalanceListener {
    private static final Logger LOG = Logger.getLogger(BacklogPartitions.class);

    @Override
    public void onPartitionsAssigned(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
        changed(consumer, partitions);
    }

    @Override
    public void onPartitionsRevoked(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
        changed(consumer, partitions);
    }

    static void changed(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
        if (consumer == null) {
            return;
        }
        try {
            var tracker = DeliveryTracker.find(consumer);
            if (tracker != null) {
                tracker.reassigned(partitions);
            }
        } catch (RuntimeException unavailable) {
            // Diagnostics must never interrupt assignment or the worker's slot report.
            LOG.debugf("Kafka assignment sample unavailable (%s)", unavailable.getClass().getSimpleName());
        }
    }
}
