package dev.codespire.orchestrator.work;

import io.smallrye.common.annotation.Identifier;
import jakarta.annotation.PreDestroy;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.DescribeTopicsOptions;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * Asks the broker how many partitions the topic of the build lane has. The producer is not asked: it answers from a copy that is
 * up to five minutes old, and its question for a fresh one can wait for a minute.
 *
 * <p>Ask before a claim, never inside one: the answer may take {@link #LIMIT}, and a claim holds row locks and the lock of
 * the queue. Nothing was sent at that time, so no answer costs only the choice: the command goes by its key, once.
 */
@ApplicationScoped
public class WorkTopic {

    static final Duration LIMIT = Duration.ofSeconds(2);

    private static final Logger LOG = Logger.getLogger(WorkTopic.class);

    @ConfigProperty(name = "mp.messaging.outgoing.run-commands-out.topic")
    String topic;

    @Inject
    @Identifier("default-kafka-broker")
    Map<String, Object> broker;

    /** A test makes one that cannot be made. */
    Function<Map<String, Object>, Admin> clients = Admin::create;

    /** Made at the first question and kept: each new one is a new connection. */
    private Admin admin;

    /**
     * One pass sends many rows, and each question to a silent broker takes {@link #LIMIT}. So after one without an answer the
     * rest of the pass does not ask. A number is never kept: the topic can be made again between two rows.
     */
    Supplier<KnownPartitions> forOnePass() {
        AtomicBoolean isSilent = new AtomicBoolean();
        return () -> {
            KnownPartitions known = isSilent.get() ? KnownPartitions.UNKNOWN : partitions();
            isSilent.set(!known.isKnown());
            return known;
        };
    }

    /** Never throws. */
    KnownPartitions partitions() {
        try {
            DescribeTopicsOptions patience = new DescribeTopicsOptions().timeoutMs(Math.toIntExact(LIMIT.toMillis()));
            return new KnownPartitions(client().describeTopics(List.of(topic), patience).topicNameValues().get(topic)
                    .get(LIMIT.toMillis(), TimeUnit.MILLISECONDS).partitions().size());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return unknown(interrupted);
        } catch (ExecutionException refused) {
            return unknown(refused.getCause());
        } catch (TimeoutException | RuntimeException failure) {
            return unknown(failure);
        }
    }

    /** The kind only: the text of a broker or of a refused setting can hold what no log may have. */
    private KnownPartitions unknown(Throwable failure) {
        LOG.warnf("the broker did not say how many partitions %s has (%s); the next command goes by its key, to any run worker",
                topic, failure.getClass().getSimpleName());
        return KnownPartitions.UNKNOWN;
    }

    private synchronized Admin client() {
        if (admin == null) {
            admin = clients.apply(broker);
        }
        return admin;
    }

    @PreDestroy
    synchronized void close() {
        if (admin != null) {
            admin.close(Duration.ZERO);
        }
    }
}
