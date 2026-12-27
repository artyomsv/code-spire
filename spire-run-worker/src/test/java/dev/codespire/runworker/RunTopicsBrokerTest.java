package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.NewTopic;
import org.apache.kafka.common.errors.TimeoutException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The partitions on the broker that the installs ship ({@link TestBrokerTest}). */
@QuarkusTest
class RunTopicsBrokerTest {

    private final String work = "TEST-work-" + UUID.randomUUID();

    private final String reviews = "TEST-reviews-" + UUID.randomUUID();

    private Admin admin;

    @BeforeEach
    void connect() {
        admin = Admin.create(Map.of("bootstrap.servers", BuildSlotsCase.brokers()));
    }

    @AfterEach
    void close() {
        admin.close(Duration.ZERO);
    }

    private RunTopics topics(String partitions, String lane) {
        RunTopics topics = RunTopicsTest.topics(partitions, lane, Map.of("bootstrap.servers", BuildSlotsCase.brokers()));
        topics.workTopic = work;
        topics.reviewTopic = reviews;
        topics.limit = Duration.ofSeconds(60); // A busy runner; the limit has tests of its own.
        return topics;
    }

    private int partitionsOf(String topic) {
        return new BrokerTopics(admin, Duration.ofSeconds(30)).partitionsOf(topic);
    }

    private void create(String topic, int partitions) throws Exception {
        admin.createTopics(List.of(new NewTopic(topic, Optional.of(partitions), Optional.empty()))).all()
                .get(30, TimeUnit.SECONDS);
    }

    @Test
    void theMissingTopicIsCreatedAndTheSmallOneRaised() throws Exception {
        create(reviews, 1);

        topics("12", "on").ensure(null);

        assertEquals(12, partitionsOf(work));
        assertEquals(12, partitionsOf(reviews));
    }

    @Test
    void aTopicWithMoreIsNotTouched() throws Exception {
        create(work, 5);

        topics("3", "on").ensure(null);

        assertEquals(5, partitionsOf(work));
        assertEquals(3, partitionsOf(reviews));
    }

    /** That worker reads no builds, so it makes no topic for them. */
    @Test
    void withTheLaneOffOnlyTheReviewsTopicIsMade() {
        topics("3", "off").ensure(null);

        assertEquals(3, partitionsOf(reviews));
        assertEquals(0, partitionsOf(work));
    }

    @Test
    void twoWorkersThatStartAtOnceBothSucceed() {
        // Made here, because only this thread finds the settings of this test.
        RunTopics one = topics("12", "on");
        RunTopics other = topics("12", "on");

        String logged = LoggedText.of(RunTopics.class, () -> CompletableFuture.allOf(
                startOf(one), startOf(other)).join());

        assertEquals(12, partitionsOf(work), logged);
        assertEquals(12, partitionsOf(reviews), logged);
        assertEquals(0, RunTopicsTest.count(logged, "needs 12 partitions"), logged);
    }

    /** The channels of another worker may have made the topic with one partition meanwhile. */
    @Test
    void aStartWithoutABrokerIsMadeGoodLater() throws Exception {
        RunTopics topics = topics("12", "on");
        FakeAdmin away = new FakeAdmin();
        away.failures.put(work, new TimeoutException("TEST-away"));
        away.failures.put(reviews, new TimeoutException("TEST-away"));
        topics.clients = settings -> away.client();
        topics.ensure(null);
        create(work, 1);

        topics.clients = Admin::create;
        topics.tryAgain();

        assertEquals(12, partitionsOf(work));
        assertEquals(12, partitionsOf(reviews));
        topics.clients = settings -> {
            throw new AssertionError("it was asked again after it worked");
        };
        topics.tryAgain();
    }

    /** With the class loader of this test, as a real start has the one of its application: the Kafka client loads classes by it. */
    private static CompletableFuture<Void> startOf(RunTopics topics) {
        ClassLoader loader = Thread.currentThread().getContextClassLoader();
        return CompletableFuture.runAsync(() -> topics.ensure(null), work -> {
            Thread start = new Thread(work, "TEST-start");
            start.setContextClassLoader(loader);
            start.start();
        });
    }

    @Test
    void anAnswerAfterTheLimitIsNotWaitedFor() {
        BrokerTopics late = new BrokerTopics(admin, Duration.ZERO);

        TimeoutException over = assertThrows(TimeoutException.class, () -> late.partitionsOf(work));

        assertTrue(over.getMessage().contains("is over"), over.getMessage());
    }
}
