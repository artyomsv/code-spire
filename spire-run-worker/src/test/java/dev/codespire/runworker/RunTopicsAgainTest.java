package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.scheduler.Scheduled;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.common.config.ConfigException;
import org.apache.kafka.common.errors.TimeoutException;
import org.apache.kafka.common.errors.TopicAuthorizationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** When {@link RunTopics} asks once more. That it then works is in {@link RunTopicsBrokerTest}. */
class RunTopicsAgainTest {

    private final FakeAdmin broker = new FakeAdmin();

    private final RunTopics topics = RunTopicsTest.topics("12", "on", Map.of());

    private int clients;

    @BeforeEach
    void theBrokerIsAway() {
        broker.failures.put(RunTopicsTest.WORK, new TimeoutException("TEST-away"));
        broker.failures.put(RunTopicsTest.REVIEWS, new TopicAuthorizationException("TEST-no-right"));
        topics.clients = settings -> {
            clients++;
            return broker.client();
        };
    }

    private String start() {
        return LoggedText.of(RunTopics.class, () -> topics.ensure(null));
    }

    private String again() {
        broker.asked.clear();
        return LoggedText.of(RunTopics.class, topics::tryAgain);
    }

    @Test
    void onlyATopicWithAPassingCauseIsAskedAgainAndWarnsOnce() {
        String logged = start();
        assertEquals(1, RunTopicsTest.count(logged, RunTopics.TRIES_AGAIN), logged);
        assertTrue(logged.contains(": TimeoutException.") && logged.contains(": TopicAuthorizationException."), logged);
        assertFalse(logged.contains("TEST-away") || logged.contains("TEST-no-right"), "the broker's own words: " + logged);

        for (int minute = 0; minute < 2; minute++) {
            assertEquals("", again());
            assertEquals(List.of(RunTopicsTest.WORK), broker.asked);
        }
    }

    @Test
    void aCauseThatStaysEndsTheTriesWithItsOwnWarning() {
        start();
        broker.failures.put(RunTopicsTest.WORK, new TopicAuthorizationException("TEST-no-right"));

        String logged = again();

        assertEquals(1, RunTopicsTest.count(logged, "TopicAuthorizationException"), logged);
        assertEquals(0, RunTopicsTest.count(logged, RunTopics.TRIES_AGAIN), logged);
        again();
        assertEquals(List.of(), broker.asked);
        assertEquals(2, clients);
    }

    /** It left its topics, and a change would move the partitions of the others. */
    @Test
    void aWorkerInADrainAsksNothing() {
        start();
        topics.hand.drain();

        again();

        assertEquals(1, clients);
    }

    /** The container of the broker is gone for a moment, and its name with it. */
    @Test
    void aNameThatNobodyKnowsForAMomentDoesNotEndTheTries() {
        start();
        topics.clients = settings -> {
            throw new ConfigException("TEST-unresolved");
        };
        assertEquals("", again());

        topics.clients = settings -> broker.client();
        again();

        assertEquals(List.of(RunTopicsTest.WORK), broker.asked);
    }

    /** The channels start without this client, and the first of them makes the topics with one partition. */
    @Test
    void aNameThatNobodyKnowsAtTheStartIsTriedAgain() {
        topics.clients = settings -> {
            throw new ConfigException("TEST-unresolved");
        };
        String logged = start();
        assertEquals(2, RunTopicsTest.count(logged, RunTopics.TRIES_AGAIN), logged);

        topics.clients = settings -> broker.client();
        again();

        assertEquals(List.of(RunTopicsTest.WORK, RunTopicsTest.REVIEWS), broker.asked);
    }

    /** A real client ends its open calls when it is closed. */
    @Test
    void aStopEndsTheTryUnderWay() throws Exception {
        start();
        FakeAdmin silent = new FakeAdmin();
        silent.failures.put(RunTopicsTest.WORK, new IllegalStateException("TEST-closed"));
        CountDownLatch looks = new CountDownLatch(1);
        silent.during = () -> {
            looks.countDown();
            awaitClose(silent);
        };
        topics.clients = settings -> {
            clients++;
            return silent.client();
        };
        CompletableFuture<String> under = CompletableFuture.supplyAsync(this::again);
        assertTrue(looks.await(20, TimeUnit.SECONDS));

        topics.stop(null);

        assertEquals("", under.get(20, TimeUnit.SECONDS), "a failure that the stop made is no news");
        again();
        assertEquals(2, clients, "it asked after the stop");
    }

    private static void awaitClose(FakeAdmin admin) {
        try {
            assertTrue(admin.closed.await(60, TimeUnit.SECONDS), "nobody closed the client");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void itIsTriedEachMinute() throws NoSuchMethodException {
        assertEquals("60s", RunTopics.class.getDeclaredMethod("tryAgain").getAnnotation(Scheduled.class).every());
    }
}
