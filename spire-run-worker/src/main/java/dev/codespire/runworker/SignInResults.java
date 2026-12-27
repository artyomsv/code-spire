package dev.codespire.runworker;

import dev.codespire.contract.event.HarnessSignInResult;
import io.smallrye.reactive.messaging.kafka.Record;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.jboss.logging.Logger;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Sends a sign-in's results, keyed by the sign-in id. Never logs a result: a completed one carries a sealed
 * credential.
 */
final class SignInResults {

    private static final Logger LOG = Logger.getLogger(SignInResults.class);

    private final Emitter<Record<String, HarnessSignInResult>> emitter;

    private final long ackSeconds;

    SignInResults(Emitter<Record<String, HarnessSignInResult>> emitter, long ackSeconds) {
        this.emitter = emitter;
        this.ackSeconds = ackSeconds;
    }

    /**
     * Publishes, and waits for the broker to say so.
     *
     * @return true when it was acknowledged. An answer rather than {@code void}, because a caller may be about to
     *     destroy the only other copy of what it just sent.
     */
    boolean deliver(HarnessSignInResult result) {
        return await(result.signInId(), send(result));
    }

    /** Publishes without waiting, for a caller that waits later. A send that is refused at once fails the future. */
    CompletableFuture<?> send(HarnessSignInResult result) {
        try {
            return emitter.send(Record.of(result.signInId(), result)).toCompletableFuture();
        } catch (RuntimeException refused) {
            return CompletableFuture.failedFuture(refused);
        }
    }

    boolean await(String signInId, CompletableFuture<?> sent) {
        return await(signInId, sent, Duration.ofSeconds(ackSeconds));
    }

    boolean await(String signInId, CompletableFuture<?> sent, Duration wait) {
        try {
            sent.get(wait.toNanos(), TimeUnit.NANOSECONDS);
            return true;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (RuntimeException | ExecutionException | TimeoutException undelivered) {
            LOG.errorf(undelivered, "sign-in %s: a result could not be published", signInId);
            return false;
        }
    }

    /**
     * Publishes without waiting. For a step report sent from inside the runtime's own watch: waiting there on the
     * broker would hold up the start it reports on, and a lost step changes nothing a sign-in is.
     */
    void post(HarnessSignInResult result) {
        try {
            emitter.send(Record.of(result.signInId(), result)).whenComplete((done, failure) -> {
                if (failure != null) {
                    LOG.warnf("sign-in %s: a progress report could not be published (%s)", result.signInId(),
                            failure.getClass().getSimpleName());
                }
            });
        } catch (RuntimeException undelivered) {
            LOG.warnf("sign-in %s: a progress report could not be published (%s)", result.signInId(),
                    undelivered.getClass().getSimpleName());
        }
    }
}
