package dev.codespire.runworker;

import org.jboss.logging.Logger;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** A live unit's two log readers, and what they fill: the agent's events and the publisher's report. */
record LogReaders(Future<?> agent, Future<?> publisher, RunEventFold seen, LatePublish late) {

    private static final Logger LOG = Logger.getLogger(RunLauncher.class);

    /** How long a failed salvage waits for the log readers to deliver what they already hold. */
    private static final Duration READER_GRACE = Duration.ofSeconds(5);

    /** Asked each time, not kept: after a second gate it is another one. */
    PublisherOutcome outcome() {
        return late.outcome();
    }

    /**
     * A reader fault after a good salvage is a logging fault, not a run fault: the exit code and
     * whatever was read still decide the result, and the unit is still destroyed.
     */
    void await(String runId) {
        for (Future<?> reader : List.of(agent, publisher)) {
            try {
                reader.get();
            } catch (ExecutionException e) {
                LOG.errorf(e.getCause(), "run %s: a log reader failed; interpreting what was read", runId);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    /** Gives both readers a moment to deliver what they hold, then interrupts them. */
    void awaitBriefly() {
        long deadline = System.nanoTime() + READER_GRACE.toNanos();
        for (Future<?> reader : List.of(agent, publisher)) {
            try {
                reader.get(Math.max(0, deadline - System.nanoTime()), TimeUnit.NANOSECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (ExecutionException | TimeoutException e) {
                // A reader that failed or is still following: interrupted below either way.
            }
        }
        agent.cancel(true);
        publisher.cancel(true);
    }
}
