package dev.codespire.orchestrator.dlq;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.smallrye.reactive.messaging.annotations.Blocking;
import io.smallrye.reactive.messaging.kafka.api.IncomingKafkaRecordMetadata;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.apache.kafka.common.header.Header;
import org.eclipse.microprofile.reactive.messaging.Acknowledgment;
import org.eclipse.microprofile.reactive.messaging.Incoming;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.jboss.logging.Logger;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Stores one entry per Kafka topic, partition, offset and record timestamp.
 * Redelivery after commit leaves the original fields and any replay or discard decision intact.
 * Without Kafka metadata each message gets a fresh ID.
 * A data exception or a rejected null payload gets one fixed diagnostic and one acknowledgement.
 * PostgreSQL errors can quote the entire row, so never log the exception or any record fields.
 * Other storage failures hold this ordered delivery until a local retry succeeds or confirms
 * rejection. Only dlq-in disables the pending-record age check. Database health still applies.
 * Never pass storage failures to the connector's ignore strategy, which prevents DLQ loops but
 * would advance past the unstored record. Interruption leaves it pending for redelivery.
 */
@ApplicationScoped
public class DlqConsumer {

    private static final Logger LOG = Logger.getLogger(DlqConsumer.class);
    private static final String REASON_HEADER = "dead-letter-reason";

    @Inject
    DlqRepository repository;

    @Inject
    ObjectMapper mapper;

    @FunctionalInterface
    interface RetryWait {
        void pause(long millis) throws InterruptedException;
    }

    RetryWait retryWait = Thread::sleep;

    @Incoming("dlq-in")
    @Blocking(ordered = true)
    @Acknowledgment(Acknowledgment.Strategy.MANUAL)
    public CompletionStage<Void> on(Message<String> record) {
        DlqInsert entry = toInsert(record);
        boolean warned = false;
        while (true) {
            try {
                repository.record(entry);
                break;
            } catch (RuntimeException failure) {
                if (contentRejected(failure, entry.payload())) {
                    LOG.error("Dropping dead letter because PostgreSQL rejected its content");
                    break;
                }
                if (!warned) {
                    LOG.warn("Dead-letter storage failed, retrying locally");
                    warned = true;
                }
                // record() has closed its JDBC resources before we wait.
                try {
                    retryWait.pause(5_000);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    // Keep the ordered channel pending without triggering the connector's ignore path.
                    return new CompletableFuture<>();
                }
            }
        }
        return record.ack();
    }

    // A JDBC wrapper may have no state of its own. Conflicting states make the diagnosis uncertain.
    static boolean contentRejected(Throwable failure, String payload) {
        var pending = new ArrayDeque<Throwable>();
        var seen = Collections.newSetFromMap(new IdentityHashMap<Throwable, Boolean>());
        pending.add(failure);
        boolean rejected = false;
        while (!pending.isEmpty()) {
            Throwable cause = pending.remove();
            if (!seen.add(cause)) {
                continue;
            }
            if (cause.getCause() != null) {
                pending.add(cause.getCause());
            }
            if (cause instanceof SQLException sql) {
                if (sql.getNextException() != null) {
                    pending.add(sql.getNextException());
                }
                String state = sql.getSQLState();
                if (state == null) {
                    continue;
                }
                if ((state.length() == 5 && state.startsWith("22"))
                        || (payload == null && state.equals("23502"))) {
                    rejected = true;
                } else {
                    return false;
                }
            }
        }
        return rejected;
    }

    private DlqInsert toInsert(Message<String> record) {
        String payload = record.getPayload();
        IncomingKafkaRecordMetadata<String, String> metadata =
                record.getMetadata(IncomingKafkaRecordMetadata.class).orElse(null);
        String type = messageType(payload);
        return new DlqInsert(deliveryId(metadata), keyOf(metadata), type, DlqTopics.forType(type),
                reasonOf(metadata), payload);
    }

    private static UUID deliveryId(IncomingKafkaRecordMetadata<?, ?> metadata) {
        if (metadata == null) {
            return UUID.randomUUID();
        }
        // Persisted identity: keep this encoding stable. Kafka topic names cannot contain ':'.
        // A recreated topic can reuse offsets. The record timestamp survives redelivery.
        String name = "dlq-entry:" + metadata.getTopic() + ":" + metadata.getPartition()
                + ":" + metadata.getOffset() + ":" + metadata.getTimestamp().toEpochMilli();
        return UUID.nameUUIDFromBytes(name.getBytes(StandardCharsets.UTF_8));
    }

    private static String keyOf(IncomingKafkaRecordMetadata<String, String> metadata) {
        return metadata == null ? null : metadata.getKey();
    }

    private static String reasonOf(IncomingKafkaRecordMetadata<String, String> metadata) {
        if (metadata == null) {
            return null;
        }
        Header header = metadata.getHeaders().lastHeader(REASON_HEADER);
        return header == null || header.value() == null ? null : new String(header.value(), StandardCharsets.UTF_8);
    }

    private String messageType(String payload) {
        if (payload == null) {
            return "";
        }
        try {
            return mapper.readTree(payload).path("type").asText("");
        } catch (JsonProcessingException e) {
            return "";
        }
    }
}
