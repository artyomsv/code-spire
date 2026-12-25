package dev.codespire.runtime.docker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.time.Duration;
import java.util.Iterator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.function.Supplier;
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
