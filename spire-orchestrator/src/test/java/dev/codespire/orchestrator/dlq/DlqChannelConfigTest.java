package dev.codespire.orchestrator.dlq;

import static org.junit.jupiter.api.Assertions.assertEquals;

import io.smallrye.config.SmallRyeConfigBuilder;
import io.smallrye.config.source.yaml.YamlConfigSource;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class DlqChannelConfigTest {

    private static final String CHANNEL = "mp.messaging.incoming.dlq-in.";
    private static final String AGE = "throttled.unprocessed-record-max-age.ms";

    @Test
    void onlyDeadLettersCanWaitIndefinitelyWithoutFailingChannelHealth() throws IOException {
        // Load only the shipped YAML so test and environment overrides cannot supply missing settings.
        var config = new SmallRyeConfigBuilder().addDefaultInterceptors()
                .withSources(new YamlConfigSource(DlqConsumer.class.getResource("/application.yml")))
                .build();

        assertEquals(0, config.getValue(CHANNEL + AGE, Integer.class));
        for (String name : config.getPropertyNames()) {
            if (name.endsWith(AGE)) {
                assertEquals(CHANNEL + AGE, name, "Unexpected channel or global age override");
            }
        }
        assertEquals("throttled", config.getValue(CHANNEL + "commit-strategy", String.class));
        assertEquals(false, config.getValue(CHANNEL + "enable.auto.commit", Boolean.class));
        assertEquals("ignore", config.getValue(CHANNEL + "failure-strategy", String.class));
    }
}
