package dev.codespire.orchestrator.work;

import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.jboss.logging.Logger;

/** One read about the failed checks, and the one log line that it leaves when it ends without an answer. */
final class CheckRead<T> {
    private static final Logger LOG = Logger.getLogger(CheckRead.class);

    /** @param id the forge's handle of the log or the job, or the commit for a read that belongs to no single check */
    record Name(String kind, String id) {}

    interface Snapshot<T> {
        T frozen() throws InterruptedException;
    }

    record Recovery<T>(CheckRead<?> input, Snapshot<T> snapshot) {}

    private final Name name;
    private final Future<T> answer;
    private final Recovery<T> recovery;
    private final long started = System.nanoTime();
    private boolean isTold;
    private volatile boolean timedOut;

    boolean timedOut() { return timedOut; }

    CheckRead(Name name, Future<T> answer, Recovery<T> recovery) {
        this.name = name;
        this.answer = answer;
        this.recovery = recovery;
    }

    static <T> CheckRead<T> answered(T answer) {
        return new CheckRead<>(new Name("none", "none"), CompletableFuture.completedFuture(answer), null);
    }

    /** A timeout can still yield confirmed progress, including when the post-call clock check failed. */
    T await(long deadline) throws InterruptedException {
        try {
            return answer.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
        } catch (ExecutionException failed) {
            tell(failed.getCause());
            if (!(failed.getCause() instanceof TimeoutException)) return null;
            timedOut = true;
        } catch (CancellationException cancelled) {
            tell(cancelled);
        } catch (TimeoutException late) {
            timedOut = true;
            tell(late);
            answer.cancel(true);
        }
        return recovery == null ? null : recovery.snapshot().frozen();
    }

    /** Several callers wait for one read. The type only: a forge error can quote its response, and that can be log text. */
    private synchronized void tell(Throwable ended) {
        CheckRead<?> input = recovery == null ? null : recovery.input();
        if (input != null && input.answer.state() != Future.State.SUCCESS) {
            input.tell(ended);
            return;
        }
        if (isTold) return;
        isTold = true;
        LOG.warnf("failed checks: the read of %s %s ended without an answer after %d ms (%s)", name.kind(), name.id(),
                Duration.ofNanos(System.nanoTime() - started).toMillis(), ended.getClass().getName());
    }
}
