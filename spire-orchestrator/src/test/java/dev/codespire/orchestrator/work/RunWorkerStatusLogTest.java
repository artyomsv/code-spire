package dev.codespire.orchestrator.work;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunWorkerStatus;
import io.quarkus.test.junit.QuarkusTest;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.jboss.logmanager.ExtLogRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** A status that cannot be read or stored is named in the log, and nothing of its text is. */
@QuarkusTest
class RunWorkerStatusLogTest {

    private static final String PRIVATE = "TESTprivate";

    /** Each line with the messages of its whole failure. */
    private static List<String> linesOf(Class<?> source, Runnable action) {
        List<String> lines = new CopyOnWriteArrayList<>();
        Handler handler = new Handler() {
            @Override public void publish(LogRecord line) {
                StringBuilder text = new StringBuilder(
                        line instanceof ExtLogRecord formatted ? formatted.getFormattedMessage() : line.getMessage());
                for (Throwable cause = line.getThrown(); cause != null; cause = cause.getCause()) {
                    text.append('\n').append(cause);
                }
                lines.add(text.toString());
            }
            @Override public void flush() { }
            @Override public void close() { }
        };
        Logger logger = Logger.getLogger(source.getName());
        logger.addHandler(handler);
        try {
            action.run();
        } finally {
            logger.removeHandler(handler);
        }
        return lines;
    }

    @ParameterizedTest
    @ValueSource(strings = {PRIVATE, "{\"buildSlots\":1,\"sequence\":1,\"at\":\"" + PRIVATE + "\"}"})
    void aRecordThatCannotBeReadIsNotQuoted(String record) {
        List<String> lines = linesOf(RunWorkerStatusDeserializer.class, () -> {
            try (RunWorkerStatusDeserializer deserializer = new RunWorkerStatusDeserializer()) {
                assertNull(deserializer.deserialize("cs.run-worker-status", record.getBytes(StandardCharsets.UTF_8)));
            }
        });

        assertEquals(1, lines.size());
        assertTrue(lines.getFirst().contains("cs.run-worker-status"), lines.getFirst());
        assertFalse(lines.getFirst().contains(PRIVATE), lines.getFirst());
    }

    private static String lineOfARefusedStatus(String workerId) {
        RunWorkerStatusConsumer consumer = new RunWorkerStatusConsumer();
        consumer.workers = new RunWorkers() {
            @Override
            void keep(RunWorkerStatus status) {
                throw new IllegalStateException("TEST storage failed", new IllegalArgumentException(PRIVATE));
            }
        };

        List<String> lines = linesOf(RunWorkerStatusConsumer.class,
                () -> consumer.keep(new RunWorkerStatus(workerId, "DOCKER", 1, 1, Instant.EPOCH)));

        assertEquals(1, lines.size());
        assertFalse(lines.getFirst().contains(PRIVATE), lines.getFirst());
        return lines.getFirst();
    }

    @Test
    void aStatusThatCannotBeStoredIsNotQuoted() {
        String id = new UUID(0, 1).toString();
        assertTrue(lineOfARefusedStatus(id).contains(id), "a real id is shown");

        for (String text : List.of(PRIVATE, id + PRIVATE, PRIVATE + id, id + "\n" + PRIVATE)) {
            String line = lineOfARefusedStatus(text);
            assertTrue(line.contains(WorkerStatusText.NO_ID), line);
            assertFalse(line.contains(id), line);
        }
    }
}
