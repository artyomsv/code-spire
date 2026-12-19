package dev.codespire.orchestrator.usage;

import dev.codespire.contract.usage.ForgeApiUsageReported;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

@io.quarkus.test.junit.QuarkusTest
class ForgeApiUsageDeserializerTest {

    private static final String TOPIC = "cs.forge-api-usage";

    @Test
    void aPoisonRecordIsDroppedNotThrown() {
        try (ForgeApiUsageDeserializer deserializer = new ForgeApiUsageDeserializer()) {
            assertNull(deserializer.deserialize(TOPIC, "not json".getBytes(StandardCharsets.UTF_8)));
        }
    }

    @Test
    void aMessageIsRead() {
        String json = "{\"instanceId\":\"TEST-instance\",\"windowStart\":\"2026-12-19T10:00:00Z\","
                + "\"windowEnd\":\"2026-12-19T10:01:00Z\",\"counts\":[{\"source\":\"scm|TEST-host|TEST-1\","
                + "\"method\":\"GET\",\"pathTemplate\":\"/user\",\"statusClass\":\"2xx\",\"calls\":2,"
                + "\"limitedCalls\":0}],\"limits\":[],\"refusals\":[]}";
        try (ForgeApiUsageDeserializer deserializer = new ForgeApiUsageDeserializer()) {
            ForgeApiUsageReported read = deserializer.deserialize(TOPIC, json.getBytes(StandardCharsets.UTF_8));

            assertEquals("TEST-instance", read.instanceId());
            assertEquals(2, read.counts().getFirst().calls());
        }
    }
}
