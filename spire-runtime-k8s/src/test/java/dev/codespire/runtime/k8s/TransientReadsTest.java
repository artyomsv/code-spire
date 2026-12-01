package dev.codespire.runtime.k8s;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.api.model.StatusBuilder;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Which read faults are tried again, and that the tries end at the deadline with the named failure. */
class TransientReadsTest {

    private static KubernetesClientException answered(int code, String reason) {
        return new KubernetesClientException(new StatusBuilder().withCode(code).withReason(reason)
                .withMessage("TEST-raw-reply").build());
    }

    private static long inSeconds(int seconds) {
        return System.nanoTime() + Duration.ofSeconds(seconds).toNanos();
    }

    @Test
    void aReadThatFailsOnceThenAnswersIsTheAnswer() {
        AtomicInteger calls = new AtomicInteger();

        String answer = TransientReads.within(() -> {
            if (calls.getAndIncrement() == 0) {
                throw answered(503, "ServiceUnavailable");
            }
            return "TEST-answer";
        }, inSeconds(10), "TEST read");

        assertEquals("TEST-answer", answer);
        assertEquals(2, calls.get());
    }

    @Test
    void aReadThatKeepsFailingEndsWithTheNamedFailureInsideTheBound() {
        long started = System.nanoTime();

        RuntimeCallFailedException failed = assertThrows(RuntimeCallFailedException.class,
                () -> TransientReads.within(() -> {
                    throw answered(503, "ServiceUnavailable");
                }, inSeconds(2), "TEST read"));

        assertEquals("TEST read: the API server answered 503 (ServiceUnavailable)", failed.getMessage());
        assertTrue(System.nanoTime() - started < Duration.ofSeconds(4).toNanos());
    }

    @Test
    void aRefusalIsNotTriedAgain() {
        AtomicInteger calls = new AtomicInteger();

        RuntimeCallFailedException failed = assertThrows(RuntimeCallFailedException.class,
                () -> TransientReads.within(() -> {
                    calls.incrementAndGet();
                    throw answered(403, "Forbidden");
                }, inSeconds(10), "TEST read"));

        assertEquals(1, calls.get());
        assertFalse(failed.getMessage().contains("TEST-raw-reply"), failed.getMessage());
    }

    @Test
    void transientFaultsAreUnreachableTooManyRequestsServerErrorsAndBrokenStreams() {
        assertTrue(TransientReads.isTransient(new KubernetesClientException("TEST unreachable")));
        assertTrue(TransientReads.isTransient(answered(429, "TooManyRequests")));
        assertTrue(TransientReads.isTransient(answered(500, "InternalError")));
        assertFalse(TransientReads.isTransient(answered(404, "NotFound")));
        AtomicInteger calls = new AtomicInteger();
        assertEquals(1, TransientReads.within(() -> {
            if (calls.getAndIncrement() == 0) {
                throw new UncheckedIOException(new IOException("TEST reset"));
            }
            return 1;
        }, inSeconds(10), "TEST read"));
    }
}
