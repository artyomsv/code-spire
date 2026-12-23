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
 * <p>An ordinary pushing run is published late, and a held build is gated late: its late publisher prints the checkpoint and
 * pushes nothing, and the publication is a later step of its own. A read-only unit's publisher pushes nothing and stays
 * beside its agent on every arm.
 */
final class LatePublish {

    static final String STOPPED = "the run was stopped before its work was published";
    static final String GATE_NOT_CLEAN = "the build's checkpoint was not observed: ";

    private final RunRuntime runtime;
    private final RunHandle handle;
    private final PublisherOutcome outcome;
    private final boolean late;
    /** A held build: its late publisher is a gate, which answers with a checkpoint and can never have pushed. */
    private final boolean held;
    private PublishEnd end = PublishEnd.beside();

    /** @param wrapper the read-only or held command around the run, or null for an ordinary pushing run */
    LatePublish(RunRuntime runtime, RunHandle handle, RunCommand wrapper) {
        this.runtime = runtime;
        this.handle = handle;
        this.outcome = PublisherOutcome.forUnit(wrapper);
        this.held = wrapper instanceof RunCommand.ExecuteWorkRun;
        this.late = (wrapper == null || held) && publishesLate(runtime);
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
        Map<String, String> store = held ? observer.storeEnvironment(outcome.stored()) : Map.of();
        boolean isAllowed = observer.mayPublish(); // The last question: the gate holds the write credential.
        WorkerStopped.check(observer::isAbandoned); // The records were read and a report was sent since the last look.
        if (!isAllowed) {
            end = PublishEnd.notStarted(STOPPED);
            return;
        }
        try {
            end = runtime.publish(handle, store, outcome::accept);
        } catch (RuntimeException e) {
            end = PublishEnd.unread(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
        WorkerStopped.check(observer::isAbandoned); // The wait for this publisher may have been interrupted.
        if (end.state() == PublishEnd.State.ENDED && !answered()) {
            end = PublishEnd.unread("the publisher ended and did not say how");
        }
    }

    private boolean answered() {
        return held ? outcome.gateAnswered() : outcome.publicationReported();
    }

    /**
     * A held build whose gate did not end cleanly is no ready build, whatever checkpoint line was read: a gate that was
     * killed may not have reached the last bundle. The exception is a gate that said that it had checked them all: it was
     * killed while it sent the build to a build store, and the build is on its disk. Any other is PUBLISHER_FAILED, and
     * never SALVAGE_FAILED, because a gate cannot have pushed. A build that failed already keeps its own cause, unless
     * that is only the missing checkpoint: the gate says why there is none.
     */
    private RunResult shapedHeld(RunResult result, RunFailures failures, RunLauncher.Launch launch) {
        boolean wasDone = end.state() == PublishEnd.State.UNREAD && outcome.gateDone();
        boolean clean = !late || end.state() == PublishEnd.State.ENDED || wasDone;
        boolean hasOwnFailure = result instanceof RunResult.RunFailed failed
                && !HeldResults.NO_CHECKPOINT.equals(failed.detail());
        if (clean || hasOwnFailure) {
            return result;
        }
        return failures.of(launch.command(), "PUBLISHER_FAILED", GATE_NOT_CLEAN + end.reason())
                .withUsage(usageOf(result));
    }

    /**
     * A run whose publication nobody can vouch for is SALVAGE_FAILED: charged, and not retried, because a retry could
     * push beside a push nobody saw. When the publisher never started nothing was pushed, so an agent that failed keeps
     * its own cause, and only a run that looks finished is corrected.
     */
    RunResult shaped(RunResult result, RunFailures failures, RunLauncher.Launch launch) {
        if (held) {
            return shapedHeld(result, failures, launch);
        }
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
        if (result instanceof RunResult.RunWorkReady ready) {
            return ready.tokenUsage();
        }
        return result instanceof RunResult.RunFailed failed ? failed.tokenUsage() : null;
    }
}
