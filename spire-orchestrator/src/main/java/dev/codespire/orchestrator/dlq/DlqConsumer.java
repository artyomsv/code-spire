package dev.codespire.orchestrator.dlq;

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
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * Stores one entry per Kafka topic, partition, offset and record timestamp.
 * Redelivery after commit leaves the original fields and any replay or discard decision intact.
 * Without Kafka metadata each message gets a fresh ID.
 * A data exception or a rejected null payload gets one diagnostic and one acknowledgement.
 * PostgreSQL errors can quote the entire row, so never log exception messages, keys, headers or payloads.
 * Other storage failures hold this ordered delivery until a local retry succeeds or confirms
 * rejection. Only dlq-in disables the pending-record age check. Database health still applies.
 * Never pass storage failures to the connector's ignore strategy, which prevents DLQ loops but
 * would advance past the unstored record. Interruption leaves it pending for redelivery.
 */
@ApplicationScoped
public class DlqConsumer {

    private static final Logger LOG = Logger.getLogger(DlqConsumer.class);
    private static final String REASON_HEADER = "dead-letter-reason";
    private static final long RETRY_DELAY_MILLIS = 5_000;

    @Inject
    DlqRepository repository;

<<<<<<< HEAD
    @Inject
    ObjectMapper mapper;

    @FunctionalInterface
    interface RetryWait {
        void pause(long millis) throws InterruptedException;
    }

    RetryWait retryWait = Thread::sleep;

=======
>>>>>>> spire-base-e1fea9303a63fca693e8f12a4761fc9902b705a9
    @Incoming("dlq-in")
    @Blocking(ordered = true)
    @Acknowledgment(Acknowledgment.Strategy.MANUAL)
    public CompletionStage<Void> on(Message<String> record) {
<<<<<<< HEAD
        IncomingKafkaRecordMetadata<String, String> metadata =
                record.getMetadata(IncomingKafkaRecordMetadata.class).orElse(null);
        DlqInsert entry = toInsert(record.getPayload(), metadata);
        String location = metadata == null ? "entry=" + entry.id()
                : "topic=" + metadata.getTopic() + " partition=" + metadata.getPartition()
                + " offset=" + metadata.getOffset();
        boolean warned = false;
        while (!storeOrDrop(entry, location, warned)) {
            warned = true;
            if (!waitForRetry()) {
                // Keep the ordered channel pending without triggering the connector's ignore path.
                return new CompletableFuture<>();
            }
=======
        IncomingKafkaRecordMetadata<String, String> metadata = null;
        try {
            metadata = record.getMetadata(IncomingKafkaRecordMetadata.class).orElse(null);
            persist(record.getPayload(), metadata);
        } catch (RuntimeException e) {
            String position = metadata == null ? "unknown position"
                    : "partition " + metadata.getPartition() + " offset " + metadata.getOffset();
            LOG.error("Dropping cs.dlq record at " + position + " after persistence failure",
                    new IllegalStateException(DlqStorageFailure.describe(e)));
>>>>>>> spire-base-e1fea9303a63fca693e8f12a4761fc9902b705a9
        }
        return record.ack();
    }

<<<<<<< HEAD
    private boolean storeOrDrop(DlqInsert entry, String location, boolean warned) {
        try {
            repository.record(entry);
            return true;
        } catch (RuntimeException failure) {
            Diagnosis diagnosis = diagnose(failure, entry.payload());
            if (diagnosis.rejected()) {
                LOG.error("Dropping dead letter because PostgreSQL rejected its content "
                        + location + diagnosis.details());
                return true;
            }
            if (!warned) {
                LOG.warn("Dead-letter storage failed, retrying locally " + location + diagnosis.details());
            }
            return false;
        }
    }

    // record() has closed its JDBC resources before we wait.
    private boolean waitForRetry() {
        try {
            retryWait.pause(RETRY_DELAY_MILLIS);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    record Diagnosis(boolean rejected, String exceptionClass, String state) {
        String details() {
            String safeState = state != null && state.matches("[A-Z0-9]{5}") ? state : "unknown";
            return " exception=" + exceptionClass + " SQLSTATE=" + safeState;
        }
    }

    // A JDBC wrapper may have no state of its own. Conflicting states make the diagnosis uncertain.
    static Diagnosis diagnose(Throwable failure, String payload) {
        ArrayDeque<Throwable> pending = new ArrayDeque<>();
        Set<Throwable> seen = Collections.newSetFromMap(new IdentityHashMap<>());
        pending.add(failure);
        Diagnosis result = new Diagnosis(false, failure.getClass().getName(), null);
        while (!pending.isEmpty()) {
            Throwable cause = pending.remove();
            if (!seen.add(cause)) {
                continue;
            }
            if (cause.getCause() != null) {
                pending.add(cause.getCause());
            }
            if (!(cause instanceof SQLException sql)) {
                continue;
            }
            if (sql.getNextException() != null) {
                pending.add(sql.getNextException());
            }
            String state = sql.getSQLState();
            if (state != null && !isContentState(state, payload)) {
                return new Diagnosis(false, sql.getClass().getName(), state);
            }
            if (state != null || !result.rejected()) {
                result = new Diagnosis(state != null, sql.getClass().getName(), state);
            }
        }
        return result;
    }

    private static boolean isContentState(String state, String payload) {
        return (state.length() == 5 && state.startsWith("22"))
                || (payload == null && state.equals("23502"));
    }

    private DlqInsert toInsert(String payload, IncomingKafkaRecordMetadata<String, String> metadata) {
        String type = messageType(payload);
        return new DlqInsert(deliveryId(metadata), keyOf(metadata), type, DlqTopics.forType(type),
                reasonOf(metadata), payload);
=======
    private void persist(String payload, IncomingKafkaRecordMetadata<String, String> metadata) {
        repository.record(new DlqRepository.Input(UUID.randomUUID(), keyOf(metadata), reasonOf(metadata), payload));
>>>>>>> spire-base-e1fea9303a63fca693e8f12a4761fc9902b705a9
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
}
