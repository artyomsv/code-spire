package dev.codespire.runworker;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import io.quarkus.runtime.ShutdownEvent;
import io.quarkus.runtime.StartupEvent;
import jakarta.annotation.Priority;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.jboss.logging.Logger;

/**
 * Ends this worker's open read-only runs (reviews, specifications and plans) when it stops (a deploy, a drain, a
 * restart) and says so at once.
 *
 * <p>Nobody reads a unit whose worker is gone, so its agent would spend on an answer that is lost, and the review would
 * wait until the watchdog of the next worker finds the stale lease. A review is not waited for either: it may run for
 * half an hour, longer than a cluster lets a pod stay. Automatic restart runs it again; a person
 * readmits a specification or a plan. A run that pushes
 * ends here too on an arm that publishes after the agent, because nobody would publish its work; a person asks for it
 * again. Every other factory run is left as a killed process would leave it ({@link WorkerStopped}): the messaging
 * library interrupts its thread after this stop, and the next worker reports the run. Except one whose result is decided
 * ({@link RunRegistry#decided}): its unit is being removed, so the stop waits for its report as for a review's.
 *
 * <p>A run answers once ({@link RunRegistry#answerIfOpen}). One whose agent has ended keeps its own result, which is
 * paid for: the stop waits for that report instead of replacing it. Every step is guarded. A report the broker did not
 * take leaves a started unit and its lease in place: the run's own thread stops that unit, and leaves its lease alone,
 * so the watchdog reports the run. A unit that was still being created is not kept: its failed start removes it and its
 * lease, so with the broker away nothing names that run.
 *
 * <p>The whole stop ends within one {@link StopDeadline} (artyomsv/code-spire#555): every report is sent before any is awaited,
 * and each wait, the wait for a run's own report too, is bounded by the time left. With the broker away, N open runs
 * once took N times the ack wait, longer than the cluster's grace period. The stops of the units are not bounded: each
 * is one call to the runtime, and they come first because a unit holds a credential.
 */
@ApplicationScoped
public class ReadOnlyRunShutdown {

    static final String DETAIL =
            "worker_stopped: the run worker stopped during this run (a deploy, a drain or a restart)";

    private static final Duration POLL = Duration.ofMillis(100);

    private static final Logger LOG = Logger.getLogger(ReadOnlyRunShutdown.class);

    /** Shared with the sign-ins, which are stopped first. */
    @Inject
    StopDeadline deadline;

    @Inject
    RunRegistry registry;

    @Inject
    RunRuntime runtime;

    @Inject
    RunResultReporter results;

    @Inject
    WorkspaceLeases leases;

    @Inject
    RunClaimStore claims;

    /** A budget of zero or less ends the stop before any report is awaited, so every open run is left to the watchdog. */
    void check(@Observes @Priority(WorkerDrain.BEFORE_THE_CHANNELS) StartupEvent event) {
        Duration budget = deadline.budget();
        if (budget.isZero() || budget.isNegative()) {
            throw new IllegalStateException("spire.run.shutdown-budget (SPIRE_RUN_SHUTDOWN_BUDGET) is " + budget
                    + "; a stopping worker would wait for no report. Set a positive duration below the stop grace"
                    + " (90 s), for example 45s.");
        }
    }

    /**
     * First of all, for both run lanes. The sign-ins are stopped before the runs, with calls that may be slow, and a command
     * that arrives meanwhile must stay for the next worker.
     */
    void takeNoMore(@Observes @Priority(RunWorkerStatusReporter.BEFORE_THE_RUNS_END - 1) ShutdownEvent event) {
        registry.stop();
    }

    void stop(@Observes ShutdownEvent event) {
        deadline.begin();
        registry.stop();
        List<RunResult.RunFailed> stopped = answerOpenRuns();
        // Every agent first: a report may wait for the broker, and the cluster may end this process meanwhile.
        for (RunResult.RunFailed result : stopped) {
            guarded(result.runId(), "its unit could not be stopped", () -> cancel(result.runId()));
        }
        Map<String, CompletableFuture<?>> sent = new LinkedHashMap<>();
        for (RunResult.RunFailed result : stopped) {
            sent.put(result.runId(), results.send(result));
        }
        sent.forEach((runId, answer) -> guarded(runId, "its end could not be recorded",
                () -> recordReported(runId, answer)));
        awaitOwnReports();
    }

    /** The result of each run the stop answers for, built before its own thread can forget the run and who pays for it. */
    private List<RunResult.RunFailed> answerOpenRuns() {
        List<RunResult.RunFailed> stopped = new ArrayList<>();
        for (String runId : registry.unanswered()) {
            RunResult.RunFailed result = stoppedResult(runId);
            // A cancelled run's unit is stopped already, and its own thread says CANCELLED, which nothing restarts.
            if (!wasCancelled(runId) && registry.answerIfOpen(runId)) {
                stopped.add(result);
            }
        }
        return stopped;
    }

    /** The process must not end under a finished review. One that takes too long is left to the next worker's watchdog. */
    private void awaitOwnReports() {
        while (registry.isReporting() && deadline.timeLeft().isPositive()) {
            try {
                TimeUnit.NANOSECONDS.sleep(Math.min(POLL.toNanos(), deadline.timeLeft().toNanos()));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        if (registry.isReporting()) {
            LOG.warnf("a finished run did not report within %s of the stop", deadline.budget());
        }
    }

    /** A cancel that arrived while the unit was still being created is only in its claim, as {@link RunExecution} reads it. */
    private boolean wasCancelled(String runId) {
        if (registry.wasCancelled(runId)) {
            return true;
        }
        try {
            return claims.taken(runId, RunDispatcher.CANCEL_SLOT);
        } catch (RuntimeException e) {
            LOG.warnf(e, "run %s: its cancel claim could not be read while the worker stops; it is taken as not cancelled",
                    runId);
            return false;
        }
    }

    /** The registered unit, or the one a {@code create} still builds, which only the runtime's listing can name. */
    private void cancel(String runId) {
        Optional<RunHandle> registered = registry.find(runId);
        if (registered.isPresent()) {
            runtime.cancel(registered.orElseThrow());
            return;
        }
        for (RunHandle unit : runtime.discoverUnits()) {
            if (unit.runId().equals(runId)) {
                runtime.cancel(unit);
            }
        }
    }

    /**
     * Nothing was pushed. Every run that is open here publishes after its agent or never, and it takes its own answer
     * before that ({@link RunRegistry#answer}). So a {@code /fix} that the stop cuts may be asked for again.
     */
    private RunResult.RunFailed stoppedResult(String runId) {
        RunResult.RunFailed stopped = new RunResult.RunFailed(runId, RunFailureCause.WORKER_FAILED.name(), DETAIL,
                RunFailureCause.WORKER_FAILED.isRetryable(), null, List.of()).withPayer(registry.payerOf(runId).orElse(null));
        return PushFacts.of(stopped, false);
    }

    /** Only once the result is out: the preserved lease and the claim tell the watchdog to remove, not to report. */
    private void recordReported(String runId, CompletableFuture<?> answer) {
        if (!results.await(runId, answer, deadline.timeLeft())) {
            return;
        }
        claims.claim(runId, OrphanWatchdog.REAP_SLOT);
        leases.preserve(runId);
    }

    private static void guarded(String runId, String failure, Runnable step) {
        try {
            step.run();
        } catch (RuntimeException e) {
            LOG.warnf(e, "run %s: the worker stops and this run was not ended cleanly: %s", runId, failure);
        }
    }
}
