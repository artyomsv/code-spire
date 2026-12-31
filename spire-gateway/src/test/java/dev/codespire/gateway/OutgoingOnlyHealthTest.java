package dev.codespire.gateway;

import static io.restassured.RestAssured.given;
import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.test.junit.QuarkusTest;
import io.smallrye.reactive.messaging.kafka.KafkaClientService;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

@QuarkusTest
class OutgoingOnlyHealthTest {
    @Inject KafkaClientService clients;

    @Test
    void noInputWatchdogIsInstalled() {
        assertTrue(clients.getConsumerChannels().isEmpty());
        assertThrows(ClassNotFoundException.class, () -> Class.forName("dev.codespire.kafka.FetchMonitor"));
        given().get("/q/health/live").then().statusCode(200).body(not(containsString("Kafka unread backlog")));
    }
}
