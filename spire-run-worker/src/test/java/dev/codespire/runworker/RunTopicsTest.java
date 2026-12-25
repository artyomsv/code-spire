package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.quarkus.kafka.client.runtime.KafkaRuntimeConfigProducer;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.interceptor.Interceptor;
import java.lang.reflect.Proxy;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.common.config.ConfigException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

/** What {@link RunTopics} asks, of whom, and what it says when nobody answers. The real broker is in {@link RunTopicsBrokerTest}. */
class RunTopicsTest {

    static final String WORK = "TEST-work";

    static final String REVIEWS = "TEST-reviews";

    /** No broker listens there. */
    private static final String NOBODY = "localhost:1";

    static RunTopics topics(String partitions, String lane, Map<String, Object> broker) {
        RunTopics topics = new RunTopics();
        topics.setting = partitions;
        topics.workTopic = WORK;
        topics.reviewTopic = REVIEWS;
        topics.broker = broker;
        topics.buildLane = BuildLaneTest.lane(lane);
        topics.hand = new WorkInHand();
        return topics;
    }

    private static String logged(RunTopics topics) {
        return LoggedText.of(RunTopics.class, () -> topics.ensure(null));
    }

    @Test
    void onePartitionAsksTheBrokerNothing() {
        RunTopics topics = topics("1", "on", Map.of());
        topics.clients = settings -> {
            throw new AssertionError("a client was made");
        };

        assertEquals("", logged(topics));
    }

    @ParameterizedTest
    @NullSource
    @ValueSource(strings = {"", "0", "-1", "1.5", "twelve"})
    void anythingButAWholeNumberRefusesTheStart(String setting) {
        RunTopics topics = topics(setting, "on", Map.of());

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> topics.ensure(null));

        assertTrue(refused.getMessage().contains(RunTopics.VARIABLE), refused.getMessage());
        assertTrue(refused.getMessage().contains("is not a whole number from 1 to "), refused.getMessage());
        assertNull(refused.getCause(), "the parser's own text has the value");
    }

    /** A secret can be given to the wrong variable, and the log of the container keeps what the start refused. */
    @Test
    void aRefusedSettingIsNotRepeated() {
        RunTopics topics = topics("TEST-secret", "on", Map.of());

        IllegalStateException refused = assertThrows(IllegalStateException.class, () -> topics.ensure(null));

        assertFalse(refused.getMessage().contains("TEST-secret"), refused.getMessage());
    }

    @Test
    void aBrokerThatIsAwayCostsOneWarningForEachTopicAndNotTheStart() {
        RunTopics topics = topics("12", "on", Map.of("bootstrap.servers", NOBODY));
        topics.limit = Duration.ofSeconds(2);
        long began = System.nanoTime();

        String logged = logged(topics);

        assertTrue(Duration.ofNanos(System.nanoTime() - began).compareTo(Duration.ofSeconds(20)) < 0, "the start waited");
        assertEquals(1, count(logged, WORK + " needs 12 partitions"), logged);
        assertEquals(1, count(logged, REVIEWS + " needs 12 partitions"), logged);
        assertEquals(2, count(logged, ": TimeoutException"), "the kind of the client's own error: " + logged);
        assertFalse(logged.contains(NOBODY), logged);
    }

    /** The plain close waits for them, and so does the start. */
    @Test
    void theStartDoesNotWaitForCallsThatAreStillOpen() {
        List<List<Object>> closes = new ArrayList<>();
        RunTopics topics = topics("12", "on", Map.of());
        topics.clients = settings -> (Admin) Proxy.newProxyInstance(Admin.class.getClassLoader(), new Class<?>[] {Admin.class},
                (proxy, method, given) -> {
                    if (method.getName().equals("close")) {
                        closes.add(given == null ? List.of() : List.of(given));
                        return null;
                    }
                    throw new IllegalStateException("TEST-refused");
                });

        logged(topics);

        assertEquals(List.of(List.of(Duration.ZERO)), closes);
    }

    /** The client's own text of a refused setting has its value. */
    @Test
    void aWrongSettingIsNamedByItsKindOnly() {
        RunTopics topics = topics("12", "off", Map.of());
        topics.clients = settings -> {
            throw new IllegalStateException("TEST-value", new ConfigException("TEST-name", "TEST-value"));
        };

        String logged = logged(topics);

        assertTrue(logged.contains("IllegalStateException, caused by ConfigException"), logged);
        assertFalse(logged.contains("TEST-value"), logged);
    }

    @Test
    void theClientGetsTheApplicationsOwnBrokerSettings() {
        Map<String, Object> broker = new HashMap<>(Map.of(
                "bootstrap.servers", NOBODY, "security.protocol", "SASL_SSL", "sasl.jaas.config", "TEST-login",
                "ssl.engine.factory.class", "TEST-engine", KafkaRuntimeConfigProducer.TLS_CONFIG_NAME_KEY, "TEST-tls"));
        Map<String, Object> expected = Map.copyOf(broker);
        broker.put("group.id", "TEST-group");
        broker.put("auto.offset.reset", "earliest");

        assertEquals(expected, RunTopics.adminConfig(broker));
    }

    /** A channel that starts first may create the topic with one partition. */
    @Test
    void itComesBeforeTheChannelsAndAfterTheChecks() throws NoSuchMethodException {
        int priority = RunTopics.class.getDeclaredMethod("ensure", StartupEvent.class).getParameters()[0]
                .getAnnotation(Priority.class).value();

        assertTrue(priority < Interceptor.Priority.LIBRARY_BEFORE);
        assertTrue(priority > KubernetesStartupCheck.PRIORITY);
    }

    static int count(String text, String part) {
        return List.of(text.split(java.util.regex.Pattern.quote(part), -1)).size() - 1;
    }
}
