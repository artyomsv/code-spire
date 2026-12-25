package dev.codespire.runworker;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import io.smallrye.reactive.messaging.kafka.Record;
import org.apache.kafka.common.errors.RecordBatchTooLargeException;
import org.apache.kafka.common.errors.RecordTooLargeException;
import org.apache.kafka.common.errors.SerializationException;
import org.eclipse.microprofile.reactive.messaging.Emitter;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

/**
 * Publishes a lane's results with a bounded wait for the broker's acknowledgment, and never throws.
 *
 * <p>A lane acks its record before the run, so nothing after the ack may throw: the record is settled and the claim is
 * taken, and a throw would only dead-letter a command that has already run. A result that can never be sent as it is
 * ({@link #NEVER_AS_IT_IS}) is logged at ERROR and replaced by a compact {@code RunFailed} that carries no path lists — the
 * shape that gets refused is a huge one — so the orchestrator still learns the run ended. After any other failure the
 * result itself is still good, and may even arrive: the caller keeps it, and nothing may say that the run failed.
 */
final class LaneResults {

    private static final Logger LOG = Logger.getLogger(LaneResults.class);

    /** What is wrong with the record itself. Every other failure, an unknown one too, says nothing about it. */
    private static final List<Class<? extends Throwable>> NEVER_AS_IT_IS =
            List.of(RecordTooLargeException.class, RecordBatchTooLargeException.class, SerializationException.class);

    private enum Answer { TAKEN, REFUSED_AS_IT_IS, NOT_TAKEN }

    private final Emitter<Record<String, RunResult>> results;

    private final long ackSeconds;

    LaneResults(Emitter<Record<String, RunResult>> results, long ackSeconds) {
        this.results = results;
        this.ackSeconds = ackSeconds;
    }

    /** Publishes and waits for nothing: for a message on the way, which nobody sends again. A refusal is only logged. */
    void post(RunResult result) {
        try {
            results.send(Record.of(result.runId(), result)).whenComplete((done, refused) -> {
                if (refused != null) {
                    notPosted(result, refused);
                }
            });
        } catch (RuntimeException refused) {
            notPosted(result, refused);
        }
    }

    private static void notPosted(RunResult result, Throwable refused) {
        LOG.warnf("the broker did not take %s (%s)", describe(result), refused.getClass().getSimpleName());
    }

    /** @return true when the broker took the result, in full or compacted */
    boolean emit(RunResult result) {
        Answer answer = publish(result);
        if (answer == Answer.REFUSED_AS_IT_IS && result instanceof RunResult.RunFinished finished) {
            answer = publish(compact(finished));
        }
        if (answer != Answer.TAKEN) {
            LOG.errorf("run %s: the broker did not take this result, so it is not reported yet", result.runId());
        }
        return answer == Answer.TAKEN;
    }

    /**
     * Its own cause rather than an alias of WORKER_FAILED, which answers "retryable". This result can never be
     * sent as it is, so re-running the agent produces a result that is refused again for the same reason.
     * An operator raises the record limit; nobody re-runs anything.
     */
    private static RunResult compact(RunResult.RunFinished finished) {
        // A ref is a push somebody saw. No ref is not a proof of the opposite: the publisher may have been silent.
        boolean isPushed = finished.pushedRef() != null;
        RunResult.RunFailed failed = new RunResult.RunFailed(finished.runId(), "RESULT_UNPUBLISHABLE",
                "the broker refused the run's full result (" + finished.changedPaths().size()
                        + " changed paths, " + finished.blocked().size() + " blocked); "
                        + (isPushed ? "the branch is at " + finished.pushedRef() : "it is not known whether anything was pushed"),
                RunFailureCause.RESULT_UNPUBLISHABLE.isRetryable(),
                // The agent's spend survives the result being too large to publish, and this failure is the ONLY record
                // of it that reaches the orchestrator. The hosts survive too: capped at the arm, they are not the bulk.
                finished.tokenUsage(), finished.egress()).withPayer(finished.payer());
        return PushFacts.of(failed, isPushed ? Boolean.TRUE : null);
    }

    private static Answer refusalOf(Throwable failure) {
        boolean isTheRecord = Stream.iterate(failure, Objects::nonNull, Throwable::getCause)
                .anyMatch(cause -> NEVER_AS_IT_IS.stream().anyMatch(type -> type.isInstance(cause)));
        return isTheRecord ? Answer.REFUSED_AS_IT_IS : Answer.NOT_TAKEN;
    }

    private Answer publish(RunResult result) {
        try {
            // send() itself can throw synchronously — a channel with no subscriber, or one whose downstream was
            // cancelled at shutdown — and that throw would be the one escaping after the ack. Inside the guard.
            results.send(Record.of(result.runId(), result)).toCompletableFuture().get(ackSeconds, TimeUnit.SECONDS);
            return Answer.TAKEN;
        } catch (IllegalStateException e) {
            LOG.errorf(e, "the channel refused %s", describe(result));
            return refusalOf(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            LOG.errorf(e, "interrupted publishing %s", describe(result));
            return Answer.NOT_TAKEN;
        } catch (ExecutionException e) {
            LOG.errorf(e.getCause(), "the broker did not accept %s", describe(result));
            return refusalOf(e);
        } catch (TimeoutException e) {
            LOG.errorf("no broker acknowledgment within %ds for %s", ackSeconds, describe(result));
            return Answer.NOT_TAKEN;
        }
    }

    private static String describe(RunResult result) {
        return result.getClass().getSimpleName() + " for run " + result.runId();
    }
}
