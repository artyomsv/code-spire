package dev.codespire.runworker;

import java.time.Duration;
import java.util.Optional;
import java.util.concurrent.locks.LockSupport;
import org.apache.kafka.common.errors.InvalidPartitionsException;
import org.apache.kafka.common.errors.InvalidReplicationFactorException;
import org.apache.kafka.common.errors.RetriableException;
import org.apache.kafka.common.errors.TopicExistsException;
import org.jboss.logging.Logger;

/**
 * Brings a topic to the wanted number of partitions, and says what a person can do when that fails. Several workers
 * start at once, so another one may create or raise the topic between a look and the change.
 */
final class TopicPartitions {

    /** What the broker does; each call may throw the broker's or the client's own error. */
    interface Topics {
        /** @return 0 when the topic is not there */
        int partitionsOf(String topic);

        void create(String topic, int partitions);

        void raise(String topic, int partitions);
    }

    /**
     * Why a topic has too few partitions.
     *
     * @param passes whether the same request can work later, so it is worth another try
     * @param advice what a person can do
     */
    record Failure(boolean passes, String advice) {
    }

    static final int UNKNOWN = -1;

    /** One look, and one after each change that another worker can make first: create it, and raise it. */
    private static final int LOOKS = 4;

    /** A cluster of brokers may show a new topic a moment later. */
    private static final Duration BETWEEN_LOOKS = Duration.ofMillis(250);

    private static final Logger LOG = Logger.getLogger(TopicPartitions.class);

    private final Topics topics;

    private final int wanted;

    /** The number at the last look. */
    private int present = UNKNOWN;

    TopicPartitions(Topics topics, int wanted) {
        this.topics = topics;
        this.wanted = wanted;
    }

    /** Never throws: a worker works with the partitions that are there. */
    Optional<Failure> ensure(String topic) {
        present = UNKNOWN;
        try {
            bring(topic);
            return Optional.empty();
        } catch (RuntimeException failure) {
            return Optional.of(new Failure(passes(failure),
                    new Shortage(topic, wanted, present).advice(RunTopics.kindsOf(failure))));
        }
    }

    /**
     * A broker that is away, or a cluster that is not complete yet. A missing right, a wrong login and a number that the
     * broker does not take need a person.
     */
    private static boolean passes(RuntimeException failure) {
        return failure instanceof RetriableException || failure instanceof InvalidReplicationFactorException
                || failure instanceof TopicExistsException;
    }

    private void bring(String topic) {
        RuntimeException overtaken = null;
        for (int look = 1; look <= LOOKS; look++) {
            present = topics.partitionsOf(topic);
            if (present >= wanted) {
                return;
            }
            if (look == LOOKS) {
                break;
            }
            try {
                change(topic);
                return;
            } catch (TopicExistsException | InvalidPartitionsException another) {
                overtaken = another;
                LockSupport.parkNanos(BETWEEN_LOOKS.toNanos());
            }
        }
        throw overtaken;
    }

    private void change(String topic) {
        if (present == 0) {
            topics.create(topic, wanted);
        } else {
            topics.raise(topic, wanted);
        }
        LOG.infof("%s has %d partitions now", topic, wanted);
    }

    /**
     * What a person is told of a topic that did not get its partitions.
     *
     * @param present the number at the last look, or {@link #UNKNOWN}
     */
    record Shortage(String topic, int wanted, int present) {

        /** The commands are for a person, who fills in the broker's address: no setting is written to the log. */
        String advice(String why) {
            return "%s needs %d partitions (%s) and %s: %s. This worker works all the same. Beside other run workers it may get no work."
                    .formatted(topic, wanted, RunTopics.VARIABLE, found(), why) + " To do it by hand: " + commands();
        }

        private String found() {
            return switch (present) {
                case UNKNOWN -> "the broker did not say how many it has";
                case 0 -> "the topic could not be created";
                default -> "it has " + present;
            };
        }

        /** {@code rpk} adds to the present number, so it needs that number; {@code kafka-topics.sh} takes the wanted one. */
        private String commands() {
            String raise = "kafka-topics.sh --bootstrap-server <servers> --alter --topic " + topic + " --partitions " + wanted;
            return switch (present) {
                case UNKNOWN -> "look first whether the topic is there: kafka-topics.sh --bootstrap-server <servers> --describe --topic "
                        + topic + ". If it is not there: " + creation() + ". If it has fewer partitions: " + raise;
                case 0 -> creation();
                default -> raise + " or rpk topic add-partitions " + topic + " --num " + (wanted - present);
            };
        }

        private String creation() {
            return "kafka-topics.sh --bootstrap-server <servers> --create --topic " + topic + " --partitions " + wanted
                    + " or rpk topic create " + topic + " -p " + wanted;
        }
    }
}
