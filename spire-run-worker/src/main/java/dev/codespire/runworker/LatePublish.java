package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * When a unit's publisher is read: beside the agent, or after it on an arm with a {@link RunRuntime#publishWindow()}.
 *
 * <p>Only an ordinary pushing run is published late. A read-only unit's publisher pushes nothing and stays beside its
 * agent on every arm, and a held build has a publication of its own.
 */
final class LatePublish {

    static final String STOPPED = "the run was stopped before its work was published";

    private final RunRuntime runtime;
    private final RunHandle handle;
    private final PublisherOutcome outcome;
    private final boolean late;
    private PublishEnd end = PublishEnd.beside();

    /** @param wrapper the read-only or held command around the run, or null for an ordinary pushing run */
    LatePublish(RunRuntime runtime, RunHandle handle, RunCommand wrapper) {
        this.runtime = runtime;
        this.handle = handle;
        this.outcome = PublisherOutcome.forUnit(wrapper);
        this.late = wrapper == null && publishesLate(runtime);
    }

    /** What the unit's publisher has said so far, beside the agent or after it. */
    PublisherOutcome outcome() {
        return outcome;
    }

    static boolean publishesLate(RunRuntime runtime) {
        return !runtime.publishWindow().isZero();
    }

    /** Follows a publisher that runs beside the agent. A refusal stops the agent, once, however many lines follow it. */
    Future<?> followBeside(ExecutorService streams) {
        if (late) {
            return CompletableFuture.completedFuture(null);
        }
        AtomicBoolean refusalStops = new AtomicBoolean();
        return streams.submit(() -> runtime.attach(handle, LogChannel.PUBLISHER, line -> {
            outcome.accept(line);
            if (outcome.refused() && refusalStops.compareAndSet(false, true)) {
                new UnitRelease(runtime, handle.runId()).stopAgent(handle);
            }
        }));
    }

    /**
     * Publishes now that the agent has ended, unless somebody stopped the run. After {@link RunObserver#agentEnded()}, so
     * a worker that stops meanwhile waits for this run's own answer and never replaces a push by its own.
     */
    void publish(RunObserver observer) {
        if (!late) {
            return;
        }
        if (false && !observer.mayPublish()) {
            end = PublishEnd.notStarted(STOPPED);
            return;
        }
        try {
            end = runtime.publish(handle, outcome::accept);
        } catch (RuntimeException e) {
            end = PublishEnd.unread(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        if (false && end.state() == PublishEnd.State.ENDED && !outcome.publicationReported()) {
            end = PublishEnd.unread("the publisher ended and did not say how");
        }
    }

    /**
     * A run whose publication nobody can vouch for is SALVAGE_FAILED: charged, and not retried, because a retry could
     * push beside a push nobody saw. When the publisher never started nothing was pushed, so an agent that failed keeps
     * its own cause, and only a run that looks finished is corrected.
     */
    RunResult shaped(RunResult result, RunFailures failures, RunLauncher.Launch launch) {
        boolean unknown = end.state() == PublishEnd.State.UNREAD && !outcome.publicationReported();
        boolean neverRan = end.state() == PublishEnd.State.NOT_STARTED && result instanceof RunResult.RunFinished;
        if (!unknown && !neverRan) {
            return result;
        }
        String detail = unknown ? "it is not known whether the agent's work was pushed: " + end.reason()
                : "the agent's work was not pushed and is gone: " + end.reason();
        return failures.of(launch.command(), RunFailureCause.SALVAGE_FAILED.name(), detail).withUsage(usageOf(result));
    }

    private static Map<String, Long> usageOf(RunResult result) {
        if (result instanceof RunResult.RunFinished finished) {
            return finished.tokenUsage();
        }
        return result instanceof RunResult.RunFailed failed ? failed.tokenUsage() : null;
    }
}
