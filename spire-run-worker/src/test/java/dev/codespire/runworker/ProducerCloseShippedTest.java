package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.smallrye.config.SmallRyeConfig;
import io.smallrye.config.SmallRyeConfigBuilder;
import io.smallrye.config.source.yaml.YamlConfigSource;
import io.smallrye.reactive.messaging.kafka.KafkaConnectorOutgoingConfiguration;
import io.smallrye.reactive.messaging.providers.impl.ConnectorConfig;
import java.io.IOException;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;

/** How long the library lets each producer send what it still has when the worker stops. Its own value is 10 s for each. */
class ProducerCloseShippedTest {

    private static final String OUTGOING = "mp.messaging.outgoing.";

    private static final String CONNECTOR = ".connector";

    @Test
    void onlyTheResultsOfRunsKeepTheLongTime() throws IOException {
        SmallRyeConfig shipped = new SmallRyeConfigBuilder().addDefaultInterceptors()
                .withSources(new YamlConfigSource(StopTime.class.getResource("/application.yml"))).build();
        Map<String, Integer> closeTimeouts = new TreeMap<>();
        for (String name : shipped.getPropertyNames()) {
            if (name.startsWith(OUTGOING) && name.endsWith(CONNECTOR)) {
                String channel = name.substring(OUTGOING.length(), name.length() - CONNECTOR.length());
                closeTimeouts.put(channel, closeTimeoutOf(shipped, channel));
            }
        }

        assertEquals(Map.of("run-worker-status-out", 2000, "run-verifications-out", 2000, "harness-image-results-out", 2000,
                "harness-sign-in-results-out", 2000, "run-events-out", 2000, "run-results-out", 10_000), closeTimeouts);
    }

    /** As the library reads it: the channel's own value, or else the connector's. */
    private static Integer closeTimeoutOf(SmallRyeConfig shipped, String channel) {
        ConnectorConfig settings = new ConnectorConfig(OUTGOING, shipped, channel) { };
        return new KafkaConnectorOutgoingConfiguration(settings).getCloseTimeout();
    }
}
