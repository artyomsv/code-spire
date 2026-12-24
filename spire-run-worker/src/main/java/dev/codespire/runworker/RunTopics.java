package dev.codespire.runworker;

import io.quarkus.kafka.client.runtime.KafkaRuntimeConfigProducer;
import io.quarkus.runtime.StartupEvent;
import io.smallrye.common.annotation.Identifier;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import jakarta.interceptor.Interceptor;
import java.time.Duration;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.jboss.logging.Logger;

/**
 * Gives the topics that bring runs enough partitions for several run workers (artyomsv/code-spire#679). A partition is
 * read by one worker of the group, so with one partition only one worker gets work.
 *
 * <p>Before the channels start, because a consumer or a producer that comes first may create the topic with one
 * partition. With the setting at 1 the broker is asked nothing: a topic always has one.
 *
 * <p>A broker that refuses, or is away, costs a warning and not the start: this worker works with the partitions that
 * are there.
 */
@ApplicationScoped
public class RunTopics {

    static final String VARIABLE = "SPIRE_RUN_TOPIC_PARTITIONS";

    /** After the checks that can refuse the start, and before the channels, which start at {@code LIBRARY_BEFORE}. */
    static final int BEFORE_THE_CHANNELS = Interceptor.Priority.LIBRARY_BEFORE - 7;

    private static final Logger LOG = Logger.getLogger(RunTopics.class);

    @ConfigProperty(name = "spire.run.topic-partitions")
    String setting;

    @ConfigProperty(name = "mp.messaging.incoming.run-commands-in.topic")
    String workTopic;

    @ConfigProperty(name = "mp.messaging.incoming.review-runs-in.topic")
    String reviewTopic;

    @Inject
    @Identifier("default-kafka-broker")
    Map<String, Object> broker;

    @Inject
    BuildLane buildLane;

    /** For both topics together. A test waits less. */
    Duration limit = Duration.ofSeconds(10);

    /** A test counts its calls. */
    Function<Map<String, Object>, Admin> clients = Admin::create;

    /** @throws IllegalStateException only for a wrong setting, which refuses startup */
    void ensure(@Observes @Priority(BEFORE_THE_CHANNELS) StartupEvent event) {
        int wanted = partitionsOf(setting);
        if (wanted == 1) {
            return;
        }
        List<String> topics = buildLane.isOn() ? List.of(workTopic, reviewTopic) : List.of(reviewTopic);
        Admin admin;
        try {
            admin = clients.apply(impatient(adminConfig(broker)));
        } catch (RuntimeException wrong) {
            topics.forEach(topic -> LOG.warn(TopicPartitions.advice(topic, wanted, TopicPartitions.UNKNOWN,
                    "the Kafka client could not be made (" + kindsOf(wrong) + ")")));
            return;
        }
        try {
            TopicPartitions partitions = new TopicPartitions(new BrokerTopics(admin, limit), wanted);
            topics.forEach(partitions::ensure);
        } finally {
            admin.close(Duration.ZERO); // The plain close waits for calls that are still open.
        }
    }

    /**
     * What an admin client understands of the application's own broker settings, as Quarkus' {@code KafkaAdminClient}
     * picks it. The name of the TLS configuration is no Kafka setting, but the SSL engine that Quarkus puts beside it
     * throws without it.
     */
    static Map<String, Object> adminConfig(Map<String, Object> broker) {
        Map<String, Object> admin = new HashMap<>();
        broker.forEach((key, value) -> {
            if (KafkaRuntimeConfigProducer.TLS_CONFIG_NAME_KEY.equals(key) || AdminClientConfig.configNames().contains(key)) {
                admin.put(key, value);
            }
        });
        return admin;
    }

    /** Two calls fit into the limit, so a broker that is away is named by the client's own error for each topic. */
    private Map<String, Object> impatient(Map<String, Object> admin) {
        String perCall = String.valueOf(limit.toMillis() * 2 / 5);
        admin.put(AdminClientConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, perCall);
        admin.put(AdminClientConfig.REQUEST_TIMEOUT_MS_CONFIG, perCall);
        return admin;
    }

    /** The kinds only: the text of a refused setting can hold its value. */
    private static String kindsOf(Throwable wrong) {
        Set<String> kinds = new LinkedHashSet<>();
        for (Throwable cause = wrong; cause != null; cause = cause.getCause()) {
            kinds.add(cause.getClass().getSimpleName());
        }
        return String.join(", caused by ", kinds);
    }

    /** @throws IllegalStateException for anything but a whole number of at least 1, which refuses startup */
    static int partitionsOf(String setting) {
        String value = setting == null ? "" : setting.strip();
        try {
            int partitions = Integer.parseInt(value);
            if (partitions >= 1) {
                return partitions;
            }
        } catch (NumberFormatException notANumber) {
            // Refused below, with the same words as a number that is too small.
        }
        throw new IllegalStateException(VARIABLE + " (spire.run.topic-partitions) is \"" + value
                + "\"; set it to how many partitions the topics of the runs need, 1 or more. One run worker needs 1;"
                + " several need at least one each.");
    }
}
