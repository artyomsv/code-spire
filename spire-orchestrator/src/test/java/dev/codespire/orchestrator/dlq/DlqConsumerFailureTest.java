package dev.codespire.orchestrator.dlq;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.encryption.EncryptionService;
import io.quarkus.test.junit.QuarkusTest;
import io.smallrye.reactive.messaging.kafka.api.IncomingKafkaRecordMetadata;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.eclipse.microprofile.reactive.messaging.Metadata;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@QuarkusTest
class DlqConsumerFailureTest {
    private static final String MARKER = "TEST-sensitive-marker";
    private final AtomicInteger attempts = new AtomicInteger();
    private final AtomicInteger acks = new AtomicInteger();
    private final AtomicInteger nacks = new AtomicInteger();

    private DlqRepository failingRepository() {
        DlqRepository repository = new DlqRepository();
        repository.dataSource = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[]{DataSource.class}, (proxy, method, args) -> {
                    throw new AssertionError("No database access before encryption succeeds");
                });
        repository.payloads = new DlqPayloads();
        repository.payloads.mapper = new ObjectMapper();
        repository.payloads.encryption = new EncryptionService(EncryptionService.generateKeysetBase64()) {
            @Override public String encryptString(String plaintext, String aad) {
                attempts.incrementAndGet();
                throw new IllegalStateException(MARKER);
            }
        };
        return repository;
    }

    @Test
    void repositoryDropsTheSensitiveCause() {
        DlqRepository repository = failingRepository();
        DlqRepository.Input input = new DlqRepository.Input(UUID.randomUUID(), MARKER, MARKER, MARKER);
        IllegalStateException error = assertThrows(IllegalStateException.class, () -> repository.record(input));
        assertEquals(1, attempts.get());
        assertFalse(error.toString().contains(MARKER));
        assertNull(error.getCause());
        assertFalse(input.toString().contains(MARKER));
    }

    @Test
    void acknowledgesOnceWithoutSendingBackToTheDeadLetterQueue() {
        DlqConsumer consumer = new DlqConsumer();
        consumer.repository = failingRepository();
        var record = new ConsumerRecord<>("cs.dlq", 3, 71L, MARKER, MARKER);
        var metadata = Metadata.of(new IncomingKafkaRecordMetadata<>(record, "dlq-in"));
        Message<String> message = Message.of(MARKER, metadata, () -> {
            acks.incrementAndGet();
            return CompletableFuture.completedFuture(null);
        }, failure -> {
            nacks.incrementAndGet();
            return CompletableFuture.completedFuture(null);
        });
        List<LogRecord> lines = capture(() -> consumer.on(message).toCompletableFuture().join());
        assertEquals(1, attempts.get());
        assertEquals(1, acks.get());
        assertEquals(0, nacks.get());
        assertEquals(1, lines.size());
        assertFalse(lines.getFirst().getMessage().contains(MARKER));
        assertTrue(lines.getFirst().getMessage().contains("partition 3 offset 71"));
        Throwable diagnostic = lines.getFirst().getThrown();
        assertTrue(diagnostic.getMessage().contains("Failed to encrypt dead-letter payload"));
        assertTrue(diagnostic.getMessage().contains("IllegalStateException"));
        assertFalse(diagnostic.toString().contains(MARKER));
        assertNull(diagnostic.getCause());
    }

    private static List<LogRecord> capture(Runnable action) {
        List<LogRecord> lines = new ArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord record) { lines.add(record); }
            @Override public void flush() {}
            @Override public void close() {}
        };
        Logger logger = Logger.getLogger(DlqConsumer.class.getName());
        logger.addHandler(handler);
        try {
            action.run();
            return lines;
        } finally {
            logger.removeHandler(handler);
        }
    }
}
