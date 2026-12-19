package dev.codespire.orchestrator.usage;

import dev.codespire.contract.usage.ForgeApiUsageReported;
import io.quarkus.kafka.client.serialization.ObjectMapperDeserializer;
import org.jboss.logging.Logger;

/** Never throws on a poison record: a throwing deserializer kills the consumer and redelivers for ever. */
public class ForgeApiUsageDeserializer extends ObjectMapperDeserializer<ForgeApiUsageReported> {

    private static final Logger LOG = Logger.getLogger(ForgeApiUsageDeserializer.class);

    public ForgeApiUsageDeserializer() {
        super(ForgeApiUsageReported.class);
    }

    @Override
    public ForgeApiUsageReported deserialize(String topic, byte[] data) {
        try {
            return super.deserialize(topic, data);
        } catch (RuntimeException undeserializable) {
            LOG.errorf(undeserializable, "dropping an undeserializable record on %s", topic);
            return null;
        }
    }
}
