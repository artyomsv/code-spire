package dev.codespire.orchestrator.buildstore;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import dev.codespire.contract.store.BuildStoreNotice;
import org.apache.kafka.common.serialization.Serializer;

/** The wire format of {@code cs.build-stores}. Written as the interface, or the record has no {@code type}. */
public class BuildStoreNoticeSerializer implements Serializer<BuildStoreNotice> {

    private final ObjectWriter writer = new ObjectMapper().findAndRegisterModules().writerFor(BuildStoreNotice.class);

    @Override
    public byte[] serialize(String topic, BuildStoreNotice notice) {
        if (notice == null) {
            return null;
        }
        try {
            return writer.writeValueAsBytes(notice);
        } catch (JsonProcessingException impossible) {
            // Not chained: its text could hold a part of the value.
            throw new IllegalStateException("the list of build stores could not be written as JSON");
        }
    }
}
