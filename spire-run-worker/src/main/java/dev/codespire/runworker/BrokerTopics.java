package dev.codespire.runworker;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewPartitions;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.KafkaFuture;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException;

/** {@link TopicPartitions.Topics} of a real broker. All calls together end within one limit. */
final class BrokerTopics implements TopicPartitions.Topics {

    private final Admin admin;

    private final Duration limit;

    private final long deadline;

    BrokerTopics(Admin admin, Duration limit) {
        this.admin = admin;
        this.limit = limit;
        this.deadline = System.nanoTime() + limit.toNanos();
    }

    @Override
    public int partitionsOf(String topic) {
        try {
            return answer(admin.describeTopics(List.of(topic)).topicNameValues().get(topic)).partitions().size();
        } catch (UnknownTopicOrPartitionException missing) {
            return 0;
        }
    }

    /** With the broker's own replication, which only it knows. */
    @Override
    public void create(String topic, int partitions) {
        answer(admin.createTopics(List.of(new NewTopic(topic, Optional.of(partitions), Optional.empty()))).all());
    }

    @Override
    public void raise(String topic, int partitions) {
        answer(admin.createPartitions(Map.of(topic, NewPartitions.increaseTo(partitions))).all());
    }

    private <T> T answer(KafkaFuture<T> asked) {
        try {
            return asked.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (ExecutionException refused) {
            throw refused.getCause() instanceof RuntimeException own ? own : new IllegalStateException(refused.getCause());
        } catch (java.util.concurrent.TimeoutException late) {
            throw new TimeoutException("the time for this, " + limit.toSeconds() + " s, is over");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted", interrupted);
        }
    }
}
