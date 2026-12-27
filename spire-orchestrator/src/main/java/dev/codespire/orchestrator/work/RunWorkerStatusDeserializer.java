package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.RunWorkerStatus;
import dev.codespire.secrets.WithoutText;
import io.quarkus.kafka.client.serialization.ObjectMapperDeserializer;
import java.io.IOException;
import org.jboss.logging.Logger;

/**
 * Never throws on a poison record: a throwing deserializer kills the consumer and redelivers for ever.
 *
 * <p>Jackson makes 0 of -0.5 and 2 of "2", so a broken record could read as a worker with no slot. The numbers are
 * therefore checked as they were written, before the conversion, which refuses the ones that do not fit their type.
 *
 * <p>The log never has the text of the failure: Jackson quotes the record in it.
 */
public class RunWorkerStatusDeserializer extends ObjectMapperDeserializer<RunWorkerStatus> {

    private static final Logger LOG = Logger.getLogger(RunWorkerStatusDeserializer.class);
    private static final ObjectMapper AS_WRITTEN = new ObjectMapper();

    public RunWorkerStatusDeserializer() {
        super(RunWorkerStatus.class);
    }

    @Override
    public RunWorkerStatus deserialize(String topic, byte[] data) {
        try {
            JsonNode written = AS_WRITTEN.readTree(data);
            requireWholeNumber(written, "buildSlots");
            requireWholeNumber(written, "sequence");
            requireWholeNumbers(written, "partitions");
            return super.deserialize(topic, data);
        } catch (IOException | RuntimeException undeserializable) {
            LOG.errorf(WithoutText.of(undeserializable), "dropping an undeserializable record on %s", topic);
            return null;
        }
    }

    /** A worker of an older version does not write the list. */
    private static void requireWholeNumbers(JsonNode written, String field) {
        JsonNode list = written.path(field);
        if (list.isMissingNode() || list.isNull()) {
            return;
        }
        if (!list.isArray()) {
            throw new IllegalArgumentException("the field " + field + " must be a list, but it is " + list.getNodeType());
        }
        list.forEach(value -> requireWhole(value, field));
    }

    private static void requireWholeNumber(JsonNode written, String field) {
        requireWhole(written.path(field), field);
    }

    private static void requireWhole(JsonNode value, String field) {
        if (!value.isIntegralNumber()) {
            throw new IllegalArgumentException("the field " + field + " must be a whole number, but it is " + value.getNodeType());
        }
    }
}
