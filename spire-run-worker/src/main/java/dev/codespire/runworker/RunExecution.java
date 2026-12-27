package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunFailureFacts;
import dev.codespire.contract.event.RunResult;
import org.eclipse.microprofile.reactive.messaging.Message;
import org.jboss.logging.Logger;

import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.function.Function;

/**
 * One run on one lane: claim, ack, cancel read, lease, launch, report. Shared by the build lane and the review lane
 * (harness reviews, step 4), so a review run is deduplicated, cancelled and leased by the same lines as a build.
 *
 * <p>The claim on {@code run_claim} is the sole idempotency mechanism — Kafka redelivers, the claim refuses. The record
 * is acked the moment the claim is written and BEFORE the run, so its age never reaches the connector's threshold while
 * the agent works; everything after the ack is idempotent by the claim. So nothing after the ack may throw: the record
 * is settled and the claim is taken, and a throw would only dead-letter a command that has already run.
 */
final class RunExecution {

    private static final Logger LOG = Logger.getLogger(RunExecution.class);

    static final CompletionStage<Void> DONE = CompletableFuture.completedFuture(null);

    private static final Runnable NOTHING_MORE = () -> { };

    private final RunLane lane;

    private final LaneResults results;

    RunExecution(RunLane lane) {
        this.lane = lane;
        this.results = new LaneResults(lane.results(), lane.resultAckSeconds());
    }

    /** @param launch starts the run's unit for this lane, reporting the unit to the observer it is given */
    CompletionStage<Void> execute(Message<RunCommand> message, RunCommand.ExecuteRun execute,
                                  Function<RunObserver, RunResult> launch) {
        if (lane.registry().isStopping()) {
            // Neither claimed nor acked, so the broker gives the record to the next worker.
            LOG.info("the worker is stopping; this run is left for the next one");
            return DONE;
        }
        if (!lane.claims().claim(execute.runId(), RunDispatcher.EXECUTE_SLOT)) {
            // A redelivery. Not an error, and NOT a reason to re-run the agent: the first delivery
            // either finished or is finishing, and a second unit would spend money twice.
            LOG.info("already claimed; this is a redelivery");
            ack(message);
            return DONE;
        }
        ack(message);
        if (refusedBeforeStart(execute)) {
            return DONE;
        }
        run(execute, launch);
        return DONE;
    }

    /**
     * A command this lane's runtime will not run ({@code RunRuntime.refusalOf}). Claimed like any other, so a
     * redelivery runs nothing either, then refused BAD_COMMAND before any lease, credential or unit: the same command
     * is refused the same way on this runtime, so a retry would only loop.
     */
    CompletionStage<Void> refuse(Message<RunCommand> message, RunCommand.ExecuteRun execute, String refusal) {
        boolean claimed = lane.claims().claim(execute.runId(), RunDispatcher.EXECUTE_SLOT);
        ack(message);
        if (claimed) {
            say(lane.failures().of(execute, RunFailureCause.BAD_COMMAND.name(), refusal), NOTHING_MORE);
        }
        return DONE;
    }

    /**
     * Before ANY of it — the unit, the lease, the credentials, the money — a cancel that arrived while this record was
     * still on the topic, recorded in the claim table because no replica had the run in memory to stop.
     *
     * <p>GUARDED, because this is past the ack: {@code RunClaimStore.taken} fails closed by throwing, and a throw here
     * would leave the run queued for ever with its execute slot claimed. Then the lease BEFORE the unit: a crash between
     * the two leaves a lease with no unit, which the watchdog can reconcile, where the reverse leaves a sandbox holding a
     * credential that nothing knows exists. Refused rather than swallowed, because no money is spent yet.
     */
    private boolean refusedBeforeStart(RunCommand.ExecuteRun execute) {
        boolean cancelledBeforeStart;
        try {
            cancelledBeforeStart = lane.claims().taken(execute.runId(), RunDispatcher.CANCEL_SLOT);
        } catch (RuntimeException e) {
            LOG.errorf("run %s: its cancel claim could not be read (%s); no unit is created",
                    execute.runId(), e.getClass().getSimpleName());
            return refuse(execute, RunFailureCause.WORKER_FAILED,
                    "the run's cancel claim could not be read, so no sandbox was created");
        }
        if (cancelledBeforeStart) {
            LOG.info("cancelled before it started; no unit is created");
            return refuse(execute, RunFailureCause.CANCELLED, "cancelled before the run started, so no sandbox was created");
        }
        if (!lane.leases().take(execute.runId())) {
            return refuse(execute, RunFailureCause.WORKER_FAILED, "the run's lease could not be taken, so no unit was created");
        }
        return false;
    }

    /** Nothing was made for the run, and only the result can say so: its start is a message that can be lost. */
    private boolean refuse(RunCommand.ExecuteRun execute, RunFailureCause cause, String detail) {
        say(lane.failures().of(execute, cause.name(), detail).withFacts(RunFailureFacts.BEFORE_START), NOTHING_MORE);
        return true;
    }

    /**
     * Says a run's last result. One that the broker does not take is sent again ({@link OwedResults}), but not when the
     * worker stops: then its unit and its lease tell the next worker of the run.
     *
     * @param whenTaken runs once the result is out, now or later
     * @return whether it is out
     */
    private boolean say(RunResult result, Runnable whenTaken) {
        if (results.emit(result)) {
            whenTaken.run();
            return true;
        }
        if (!lane.registry().isStopping()) {
            lane.owed().keep(result, whenTaken);
        }
        return false;
    }

    private void run(RunCommand.ExecuteRun execute, Function<RunObserver, RunResult> launch) {
        // From here the run's credentials are in a container that may log them back; see LiveSecrets.
        LiveSecrets.register(execute.runId(), () -> lane.failures().scrubFor(execute));
        RunLeaseKeeper keeper = new RunLeaseKeeper(lane, results, execute);
        try {
            RunResult result = launched(execute, launch, keeper);
            if (keeper.isAbandoned() && keeper.unitRemains()) {
                left();
                return;
            }
            // Without a unit nothing names the run to the next worker, so a result that exists is said, stop or not.
            finish(execute, result, keeper);
        } catch (WorkerStopped stopped) {
            left();
        }
    }

    /** A run that a stop leaves keeps its unit, its lease and its place in the registry: nothing here may touch it now. */
    private static void left() {
        LOG.info("the worker stops; this run is left to the next worker's watchdog");
    }

    private void finish(RunCommand.ExecuteRun execute, RunResult result, RunLeaseKeeper keeper) {
        // Read BEFORE the registry forgets the run, and applied before the result is published: a cancellation not
        // reflected here is a run an operator stopped being reported as one that broke.
        boolean answeredHere = lane.registry().answer(execute.runId());
        boolean published = false;
        try {
            if (answeredHere) {
                published = publish(execute, result, keeper);
            } else {
                LOG.info("the stopping worker answered for this run already; its own result is dropped");
            }
        } finally {
            if (!published && keeper.isAbandoned()) {
                left();
            } else if (answeredHere ? published || !keeper.unitIsKept() : !keeper.unitExisted()) {
                closeSettled(keeper);
            } else {
                closeUnsettled(keeper);
            }
        }
    }

    /** Ends the run here, its lease included. */
    private void closeSettled(RunLeaseKeeper keeper) {
        try {
            // A preserved unit may still log; the watchdog forgets it when it reaps the unit.
            if (keeper.settle()) LiveSecrets.forget(keeper.runId());
        } finally {
            closeUnsettled(keeper);
        }
    }

    /**
     * Ends the run here and leaves its lease to age, so the next worker's watchdog reports the run: the stop answered for
     * it and owns the lease, or the worker stops and the run's own result was refused. A lease touched here would end
     * that run in silence.
     *
     * <p>The registry forgets the run last, because a stopping worker waits for that ({@link ReadOnlyRunShutdown}), and in
     * a finally, because a leaked entry never expires: it is the watchdog's one absolute exemption, so it would make a
     * credential-bearing sandbox unreclaimable for ever.
     */
    private void closeUnsettled(RunLeaseKeeper keeper) {
        try {
            keeper.stopKeptUnit();
        } finally {
            lane.registry().forget(keeper.runId());
        }
    }

    /**
     * Says the run's result, and who paid for it: the start that says so too may not have arrived. Only for the run's
     * one answer: see {@link RunRegistry#answer}.
     *
     * @return whether it is out
     */
    private boolean publish(RunCommand.ExecuteRun execute, RunResult result, RunLeaseKeeper keeper) {
        Runnable whenTaken = keeper.unitExisted() ? NOTHING_MORE : () -> closeReport(execute.runId());
        return say(asCancellationIfCancelled(execute, result).withPayer(execute.payer()), whenTaken);
    }

    /**
     * A start that failed has no lease, so anything of its unit that could not be deleted is an orphan to the watchdog,
     * which reports an orphan as SANDBOX_LOST: a second result, and a charge, for a run that never ran. Its result is
     * out, so its one reclamation report is taken here. Not before the publish: an unpublished failure is the
     * watchdog's to report. An unwritable claim costs only that second report.
     */
    private void closeReport(String runId) {
        try {
            lane.claims().claim(runId, OrphanWatchdog.REAP_SLOT);
        } catch (RuntimeException e) {
            LOG.warnf(e, "run %s: the failed start could not be marked as reported; a leftover of its unit may be reported"
                    + " again", runId);
        }
    }

    private RunResult launched(RunCommand.ExecuteRun execute, Function<RunObserver, RunResult> launch,
                               RunLeaseKeeper keeper) {
        try {
            return launch.apply(keeper);
        } catch (RuntimeException e) {
            // Never let an unexpected failure leave a run with no terminal result: a run that reports nothing is
            // indistinguishable from one still working. Logged without the exception: its message is the text
            // RunFailures is about to scrub, and a stack trace beside a redacted detail defeats the redaction.
            LOG.errorf("run %s failed unexpectedly (%s)", execute.runId(), e.getClass().getName());
            return lane.failures().of(execute, "WORKER_FAILED", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    /**
     * Relabel a cancelled run's outcome.
     *
     * <p>Cancelling kills the agent, so the launcher sees a non-zero exit and classifies an ordinary agent failure. That
     * is true of what it observed and wrong about what happened: an operator who stopped a run must not be told it
     * broke, and CANCELLED is not retryable. A run that FINISHED is left alone: a cancel racing the last second of a
     * successful push did not undo the push, and a review's answer that arrived is still the answer it paid for.
     */
    private RunResult asCancellationIfCancelled(RunCommand.ExecuteRun execute, RunResult result) {
        if (!(result instanceof RunResult.RunFailed failed)) {
            return result;
        }
        if (!lane.registry().wasCancelled(execute.runId()) && !cancelClaimed(execute.runId())) {
            return result;
        }
        // SALVAGE_FAILED's detail says whether the work may be on the forge, and a cancel does not answer that.
        String unknown = RunFailureCause.SALVAGE_FAILED.name().equals(failed.cause()) ? ": " + failed.detail() : "";
        return lane.failures().of(execute, RunFailureCause.CANCELLED.name(),
                "cancelled while running; the agent reported " + failed.cause() + unknown)
                .withUsage(failed.tokenUsage()).withEgress(failed.egress()).withFacts(failed.facts());
    }

    /**
     * A cancel that stopped the unit while {@code create} still ran is never in the registry: the create fails
     * (the Kubernetes arm reads the unit's cancel mark between its steps) and only the claim says why. Without this
     * read the run would be reported RUNTIME_UNAVAILABLE, which is retried. An unreadable claim leaves the result
     * as it was: the run failed either way, and this read decides only its label.
     */
    private boolean cancelClaimed(String runId) {
        try {
            return lane.claims().taken(runId, RunDispatcher.CANCEL_SLOT);
        } catch (RuntimeException e) {
            FieldedLog.warn(LOG, "the run's cancel claim could not be read; its failure keeps its own cause",
                    Map.of(RunDispatcher.RUN_ID_MDC, runId, FieldedLog.EXCEPTION_CLASS, e.getClass().getSimpleName()));
            return false;
        }
    }

    static void ack(Message<RunCommand> message) {
        message.ack().toCompletableFuture().join();
    }
}
