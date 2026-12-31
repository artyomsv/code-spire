package dev.codespire.runworker;

import io.quarkus.arc.Unremovable;
import io.smallrye.common.annotation.Identifier;
import io.smallrye.reactive.messaging.kafka.KafkaConsumerRebalanceListener;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.inject.Default;
import jakarta.inject.Inject;
import java.util.Collection;
import java.util.List;
import java.util.TreeSet;
import org.apache.kafka.clients.consumer.Consumer;
import org.apache.kafka.common.TopicPartition;
import org.jboss.logging.Logger;

/**
 * The partitions of {@code cs.run-commands} that the broker gave this worker. The orchestrator sends a command to a
 * partition of the worker that it chose, so it must know them ({@link RunWorkerStatusReporter}).
 *
 * <p>Called on the thread that polls the channel: nothing may be thrown here, and nothing waited for. A rebalance takes
 * every partition away first and then gives the new ones, so only a gift is reported.
 */
@ApplicationScoped
@Unremovable
@Default // The identifier takes it away, and the reporter asks for the plain bean.
@Identifier(WorkPartitions.LISTENER)
public class WorkPartitions implements KafkaConsumerRebalanceListener {

    /** {@code application.yml} names it. With a name, a missing listener refuses the start. */
    static final String LISTENER = "run-commands";

    private static final Logger LOG = Logger.getLogger(WorkPartitions.class);

    @Inject
    RunWorkerStatusReporter status;

    @Inject
    WorkspaceLeases leases;

    private final TreeSet<Integer> held = new TreeSet<>();

    private boolean wasGivenOne;

    @Override
    public void onPartitionsAssigned(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
        BacklogPartitions.changed(consumer, partitions);
        try {
            synchronized (held) {
                partitions.forEach(partition -> held.add(partition.partition()));
                wasGivenOne |= !partitions.isEmpty();
            }
            LOG.infof("run worker %s reads partitions %s of cs.run-commands", leases.ownerId(), now());
            status.report();
        } catch (RuntimeException failure) {
            LOG.warnf("the partitions of cs.run-commands were not told to the orchestrator (%s); the next status names them",
                    RunTopics.kindsOf(failure));
        }
    }

    /** Comes for lost partitions too. */
    @Override
    public void onPartitionsRevoked(Consumer<?, ?> consumer, Collection<TopicPartition> partitions) {
        BacklogPartitions.changed(consumer, partitions);
        synchronized (held) {
            partitions.forEach(partition -> held.remove(partition.partition()));
        }
    }

    List<Integer> now() {
        synchronized (held) {
            return List.copyOf(held);
        }
    }

    /** Whether the broker ever gave this worker a partition. */
    boolean wereAssigned() {
        synchronized (held) {
            return wasGivenOne;
        }
    }
}
