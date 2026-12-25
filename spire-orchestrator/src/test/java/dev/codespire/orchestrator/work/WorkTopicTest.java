package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.config.ConfigException;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** What the broker says of the partitions, asked of a real one. */
@QuarkusTest
class WorkTopicTest {

    /** What a claim may lose at most, whatever {@link WorkTopic#LIMIT} says. The limit is 2 s, and a busy runner adds some. */
    private static final Duration LONGEST_WAIT = Duration.ofSeconds(8);

    /** A busy runner. */
    private static final Duration PATIENCE = Duration.ofSeconds(30);

    @ConfigProperty(name = "kafka.bootstrap.servers")
    String brokers;

    private final String topic = "TEST-topic-" + UUID.randomUUID();
    private Admin admin;
    private WorkTopic asked;

    @BeforeEach
    void connect() {
        admin = Admin.create(Map.of("bootstrap.servers", brokers));
        asked = asking(brokers);
    }

    @AfterEach
    void close() {
        asked.close();
        admin.close(Duration.ZERO);
    }

    private WorkTopic asking(String servers) {
        WorkTopic made = new WorkTopic();
        made.topic = topic;
        made.broker = Map.of("bootstrap.servers", servers);
        return made;
    }

    private void create(int partitions) throws Exception {
        admin.createTopics(List.of(new NewTopic(topic, Optional.of(partitions), Optional.empty()))).all()
                .get(PATIENCE.toSeconds(), TimeUnit.SECONDS);
    }

    /** The broker may need a moment before each of its parts knows the new topic. */
    private void awaitPartitions(int partitions) throws InterruptedException {
        long end = System.nanoTime() + PATIENCE.toNanos();
        KnownPartitions known = asked.partitions();
        while (known.count() != partitions && System.nanoTime() < end) {
            Thread.sleep(200);
            known = asked.partitions();
        }
        assertEquals(new KnownPartitions(partitions), known);
    }

    @Test
    void aTopicThatWasMadeAgainWithFewerPartitionsHasTheNewNumber() throws Exception {
        create(3);
        awaitPartitions(3);

        admin.deleteTopics(List.of(topic)).all().get(PATIENCE.toSeconds(), TimeUnit.SECONDS);
        createAgain(1);

        awaitPartitions(1);
    }

    /** A broker may still be busy with the removal of the old one. */
    private void createAgain(int partitions) throws Exception {
        long end = System.nanoTime() + PATIENCE.toNanos();
        while (true) {
            try {
                create(partitions);
                return;
            } catch (ExecutionException stillThere) {
                if (System.nanoTime() > end) {
                    throw stillThere;
                }
                Thread.sleep(200);
            }
        }
    }

    @Test
    void aTopicThatIsNotThereHasNoKnownNumber() {
        assertEquals(KnownPartitions.UNKNOWN, asked.partitions());
    }

    /** A claim waits for the answer, so it must come, whatever the broker does. */
    @Test
    void aBrokerThatIsAwayHoldsTheClaimForTheLimitOnly() {
        WorkTopic away = asking("127.0.0.1:1");
        try {
            away.partitions(); // The first question loads the classes of the client.
            long began = System.nanoTime();

            assertEquals(KnownPartitions.UNKNOWN, away.partitions());

            Duration waited = Duration.ofNanos(System.nanoTime() - began);
            assertTrue(waited.compareTo(LONGEST_WAIT) < 0, "it waited " + waited);
        } finally {
            away.close();
        }
    }

    /** The text of a refused setting holds its value. */
    @Test
    void aFailureIsLoggedByItsKindOnly() {
        WorkTopic wrong = asking("TEST-broker:1");
        wrong.clients = settings -> {
            throw new ConfigException("TEST-secret");
        };
        StringWriter logged = new StringWriter();
        Handler listener = listener(new PrintWriter(logged, true));
        Logger log = Logger.getLogger(WorkTopic.class.getName());
        log.addHandler(listener);
        try {
            assertEquals(KnownPartitions.UNKNOWN, wrong.partitions());
        } finally {
            log.removeHandler(listener);
        }

        assertTrue(logged.toString().contains("ConfigException"), logged.toString());
        assertFalse(logged.toString().contains("TEST-secret"), logged.toString());
    }

    private static Handler listener(PrintWriter out) {
        return new Handler() {
            @Override
            public void publish(LogRecord entry) {
                out.println(entry.getMessage() + " " + Arrays.toString(entry.getParameters()));
                if (entry.getThrown() != null) {
                    entry.getThrown().printStackTrace(out);
                }
            }

            @Override
            public void flush() {
                // Nothing is buffered.
            }

            @Override
            public void close() {
                // Nothing is open.
            }
        };
    }
}
