package dev.codespire.runtime.k8s;

import dev.codespire.runtime.RuntimeCallFailedException;
import io.fabric8.kubernetes.client.KubernetesClientException;
import java.io.UncheckedIOException;
import java.time.Duration;
import java.util.function.Supplier;

/**
 * A read that is tried again on a transient fault until a deadline: the API server out of reach (no code), a 429, a
 * 5xx, or a stream that broke while it was read. A refusal (403, 404, any other 4xx) is final at once, and so is a
 * log that reached its bound ({@link CutLogException}), which passes through as it is. Every failure
 * is a {@link RuntimeCallFailedException} that names the answer by code and reason only ({@link ApiServerFault}).
 *
 * <p>fabric8 retries a 429, a 5xx and a connection failure itself first; this covers what is left after it gives up
 * and a log body that breaks while it is read, which fabric8 does not retry.
 */
final class TransientReads {

    static final Duration PAUSE = Duration.ofMillis(500);

    private static final int TOO_MANY_REQUESTS = 429;

    private static final int SERVER_ERROR = 500;

    private TransientReads() {
    }

    /** The read's answer; tried again on a transient fault while a pause still ends before {@code deadlineNanos}. */
    static <T> T within(Supplier<T> read, long deadlineNanos, String what) {
        while (true) {
            RuntimeCallFailedException fault;
            try {
                return read.get();
            } catch (KubernetesClientException refused) {
                fault = ApiServerFault.failed(what, refused);
                if (!isTransient(refused)) {
                    throw fault;
                }
            } catch (UncheckedIOException broken) {
                fault = new RuntimeCallFailedException(what + " ("
                        + broken.getCause().getClass().getSimpleName() + ")");
            } catch (RuntimeCallFailedException | CutLogException named) {
                throw named;
            } catch (RuntimeException broken) {
                throw new RuntimeCallFailedException(what + " (" + broken.getClass().getSimpleName() + ")");
            }
            if (System.nanoTime() + PAUSE.toNanos() > deadlineNanos || !pause()) {
                throw fault;
            }
        }
    }

    static boolean isTransient(KubernetesClientException fault) {
        int code = fault.getCode();
        return code <= 0 || code == TOO_MANY_REQUESTS || code >= SERVER_ERROR;
    }

    /** @return false when interrupted, with the flag set again */
    private static boolean pause() {
        try {
            Thread.sleep(PAUSE);
            return true;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }
}
