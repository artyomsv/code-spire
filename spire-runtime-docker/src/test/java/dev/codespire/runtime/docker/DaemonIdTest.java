package dev.codespire.runtime.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;
import java.util.logging.Handler;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

class DaemonIdTest {

    private static Optional<String> of(String first, String second) {
        Iterator<String> answers = List.of(first, second).iterator();
        return DaemonId.of(answers::next);
    }

    @Test
    void theSameAnswerTwiceIsTheId() {
        assertEquals(Optional.of("TEST-A"), of("TEST-A", " TEST-A "));
    }

    /** Podman makes a new one for each question. */
    @Test
    void anIdThatChangesBetweenTwoQuestionsIsNoId() {
        assertEquals(Optional.empty(), of("TEST-A", "TEST-B"));
    }

    /** The refusal of the start sends the reader to this line, so it must name the real cause. */
    @Test
    void aSecondQuestionThatFailsIsNotCalledAnotherId() {
        Iterator<String> once = List.of("TEST-A").iterator();
        List<LogRecord> said = new ArrayList<>();
        Handler listener = listenerTo(said);
        Logger log = Logger.getLogger(DaemonId.class.getName());
        log.addHandler(listener);
        try {
            assertEquals(Optional.empty(), DaemonId.of(once::next));
        } finally {
            log.removeHandler(listener);
        }

        assertEquals(List.of("the daemon refused the question for its id"), said.stream().map(LogRecord::getMessage).toList());
    }

    /** A proxy in front of the socket can answer with an address that has a password in it. */
    @Test
    void theTextOfARefusalIsNotLogged() {
        List<LogRecord> said = new ArrayList<>();
        Handler listener = listenerTo(said);
        Logger log = Logger.getLogger(DaemonId.class.getName());
        log.addHandler(listener);
        try {
            DaemonId.of(() -> {
                throw new IllegalStateException("https://TEST-user:TEST-password@proxy.invalid");
            });
        } finally {
            log.removeHandler(listener);
        }

        Throwable shown = said.getFirst().getThrown();
        assertTrue(shown.getMessage().contains("IllegalStateException"), shown.getMessage());
        assertFalse(shown.toString().contains("TEST-password"), shown.toString());
        assertNull(shown.getCause());
    }

    private static Handler listenerTo(List<LogRecord> said) {
        return new Handler() {
            @Override public void publish(LogRecord entry) {
                said.add(entry);
            }

            @Override public void flush() {
                // Nothing is buffered.
            }

            @Override public void close() {
                // Nothing is open.
            }
        };
    }

    @Test
    void anEmptyAnswerIsNoId() {
        assertEquals(Optional.empty(), of(" ", " "));
        assertEquals(Optional.empty(), DaemonId.of(() -> null));
    }

    /** A proxy in front of the socket may let the question through for nobody. */
    @Test
    void aRefusalIsNoId() {
        assertEquals(Optional.empty(), DaemonId.of(() -> {
            throw new IllegalStateException("TEST refused");
        }));
    }

    @Test
    @Timeout(30)
    void aDaemonThatIsSilentIsNotWaitedForForEver() {
        CountDownLatch never = new CountDownLatch(1);
        Supplier<String> silent = () -> {
            try {
                never.await();
            } catch (InterruptedException stopped) {
                Thread.currentThread().interrupt();
            }
            return "TEST-late";
        };

        assertEquals(Optional.empty(), DaemonId.of(silent, Duration.ofMillis(50)));
    }
}
