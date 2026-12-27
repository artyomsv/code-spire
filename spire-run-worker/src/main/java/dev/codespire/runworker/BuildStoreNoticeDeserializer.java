package dev.codespire.runworker;

import dev.codespire.contract.store.BuildStoreNotice;
import dev.codespire.secrets.WithoutText;
import io.quarkus.kafka.client.serialization.ObjectMapperDeserializer;
import org.jboss.logging.Logger;

/** Never throws: a deserializer that does kills its consumer. The list is repeated, so a lost one costs ten minutes. */
public class BuildStoreNoticeDeserializer extends ObjectMapperDeserializer<BuildStoreNotice> {

    private static final Logger LOG = Logger.getLogger(BuildStoreNoticeDeserializer.class);

    public BuildStoreNoticeDeserializer() {
        super(BuildStoreNotice.class);
    }

    @Override
    public BuildStoreNotice deserialize(String topic, byte[] data) {
        try {
            return super.deserialize(topic, data);
        } catch (RuntimeException unreadable) {
            LOG.errorf(WithoutText.of(unreadable), "a record on %s could not be read and is dropped", topic);
            return null;
        }
    }
}
