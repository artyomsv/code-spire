package dev.codespire.kafka;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;

import io.quarkus.test.junit.QuarkusTest;
import io.smallrye.reactive.messaging.kafka.KafkaClientService;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.consumer.ConsumerRecords;
import org.apache.kafka.common.TopicPartition;
import org.eclipse.microprofile.config.inject.ConfigProperty;
import org.junit.jupiter.api.Test;

/** Run against the real health aggregation in each consuming service. */
@QuarkusTest
class BacklogEndpointTest {
    @Inject KafkaClientService clients;
    @Inject @org.eclipse.microprofile.health.Liveness FetchMonitor.Observer observer;

    @Inject
    @ConfigProperty(name = "quarkus.application.name")
    String service;

    @Test
    void eachEnabledReaderHasItsOwnInterceptor() {
        var trackers = new java.util.HashSet<FetchRecovery.Observations>();
        for (String channel : clients.getConsumerChannels()) {
            for (var reader : clients.getConsumers(channel)) {
                var tracker = reader.runOnPollingThread(client -> {
                    return observer.forReader(channel, client);
                }).await().atMost(Duration.ofSeconds(10));
                assertInstanceOf(DeliveryTracker.class, tracker, channel);
                assertTrue(trackers.add(tracker), channel);
            }
        }
        assertFalse(trackers.isEmpty());
    }

    @Test
    void onlyTheBlockedReaderGoesDownAtExactlyOneMinuteAndDeliveryClearsIt() {
        var clock = new AtomicLong(Duration.ofHours(4).toNanos());
        var partition = new TopicPartition("TEST-private-topic", 3);
        var blocked = new DeliveryTracker(clock::get);
        var other = new DeliveryTracker(clock::get);
        blocked.configure(Map.of("client.id", "TEST-blocked"));
        other.configure(Map.of("client.id", "TEST-other"));
        try {
            blocked.channel("TEST-input", null);
            other.channel("TEST-other", null);
            var records = new ConsumerRecords<Object, Object>(Map.of(partition, List.of(
                    new ConsumerRecord<>("TEST-private-topic", 3, 42, "TEST-key", "TEST-secret"))), Map.of());
            blocked.update(Map.of());
            endpoints(true);
            long start = clock.get();
            for (int seconds = 0; seconds < 60; seconds += 5) {
                clock.set(start + Duration.ofSeconds(seconds).toNanos());
                blocked.onConsume(ConsumerRecords.empty());
                other.onConsume(records);
                var retry = blocked.update(Map.of(partition, 42L)).get(partition);
                blocked.confirmed(partition, retry, true);
            }
            clock.set(start + Duration.ofMinutes(1).toNanos() - 1);
            endpoints(true);
            clock.incrementAndGet();
            endpoints(false);
            clock.addAndGet(Duration.ofMinutes(1).toNanos());
            endpoints(false);
            assertSame(records, blocked.onConsume(records));
            endpoints(true);
        } finally {
            blocked.close();
            other.close();
        }
    }

    private void endpoints(boolean healthy) {
        for (String endpoint : List.of("/q/health/live", "/q/health")) {
            var response = given().when().get(endpoint).then().statusCode(healthy ? 200 : 503)
                    .body("status", equalTo(healthy ? "UP" : "DOWN"))
                    .body("checks.find { it.name == 'Kafka unread backlog' }.status", equalTo(healthy ? "UP" : "DOWN"));
            if (!healthy) {
                response.body(containsString(service), containsString("TEST-input/3/elapsedSeconds"),
                        not(containsString("TEST-private-topic")), not(containsString("TEST-secret")),
                        not(containsString("TEST-key")), not(containsString("TEST-other")));
            }
        }
    }
}
