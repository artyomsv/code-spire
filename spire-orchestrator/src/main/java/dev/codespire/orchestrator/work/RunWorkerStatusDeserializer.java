package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.RunWorkerStatus;
import io.quarkus.kafka.client.serialization.ObjectMapperDeserializer;
import org.jboss.logging.Logger;

/** Never throws on a poison record: a throwing deserializer kills the consumer and redelivers for ever. */
public class RunWorkerStatusDeserializer extends ObjectMapperDeserializer<RunWorkerStatus> {

    private static final Logger LOG = Logger.getLogger(RunWorkerStatusDeserializer.class);

    public RunWorkerStatusDeserializer() {
        super(RunWorkerStatus.class);
    }

    @Override
    public RunWorkerStatus deserialize(String topic, byte[] data) {
        try {
            return super.deserialize(topic, data);
        } catch (RuntimeException undeserializable) {
            LOG.errorf(undeserializable, "dropping an undeserializable record on %s", topic);
            return null;
        }
    }
}
