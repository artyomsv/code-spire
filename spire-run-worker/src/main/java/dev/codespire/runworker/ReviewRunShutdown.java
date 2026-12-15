package dev.codespire.runworker;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import io.quarkus.runtime.ShutdownEvent;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.enterprise.event.Observes;
import jakarta.inject.Inject;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import org.jboss.logging.Logger;

/**
 * Ends this worker's open review runs when it stops (a deploy, a drain, a restart) and says so at once.
 *
 * <p>Nobody reads a unit whose worker is gone, so its agent would spend on an answer that is lost, and the review would
 * wait until the watchdog of the next worker finds the stale lease. A review is not waited for either: it may run for
 * half an hour, longer than a cluster lets a pod stay. Automatic restart runs it again. Build runs are left alone:
 * their checkpoint may be held.
 *
 * <p>A run answers once ({@link RunRegistry#answerIfOpen}). One whose agent has ended keeps its own result, which is
 * paid for: the stop waits for that report ({@link #ownReportWait}) instead of replacing it. Every step is guarded. A
 * report the broker did not take leaves a started unit and its lease in place: the run's own thread stops that unit, and
 * leaves its lease alone, so the watchdog reports the run. A unit that was still being created is not kept: its failed
 * start removes it and its lease, so with the broker away nothing names that run.
 */
@ApplicationScoped
public class ReviewRunShutdown {

    static final String DETAIL =
            "worker_stopped: the run worker stopped while this review ran (a deploy, a drain or a restart)";

    private static final Duration POLL = Duration.ofMillis(100);

    private static final Logger LOG = Logger.getLogger(ReviewRunShutdown.class);

    /** How long the stop waits for runs that report their own result. Part of the chart's 60 s grace period. */
    Duration ownReportWait = Duration.ofSeconds(20);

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

    void stop(@Observes ShutdownEvent event) {
        registry.stop();
        List<String> stopped = new ArrayList<>();
        for (String runId : registry.unanswered()) {
            // A cancelled run's unit is stopped already, and its own thread says CANCELLED, which nothing restarts.
            if (!wasCancelled(runId) && registry.answerIfOpen(runId)) {
                stopped.add(runId);
            }
        }
        // Every agent first: a report may wait for the broker, and the cluster may end this process meanwhile.
        for (String runId : stopped) {
            guarded(runId, "its unit could not be stopped", () -> cancel(runId));
        }
        for (String runId : stopped) {
            guarded(runId, "its end could not be recorded", () -> report(runId));
        }
        awaitOwnReports();
    }

    /** The process must not end under a finished review. One that takes too long is left to the next worker's watchdog. */
    private void awaitOwnReports() {
        long deadline = System.nanoTime() + ownReportWait.toNanos();
        while (registry.isReporting() && System.nanoTime() < deadline) {
            try {
                TimeUnit.NANOSECONDS.sleep(POLL.toNanos());
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        if (registry.isReporting()) {
            LOG.warnf("a finished review run did not report within %s of the stop", ownReportWait);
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

    /** Only once the result is out: the preserved lease and the claim tell the watchdog to remove, not to report. */
    private void report(String runId) {
        boolean published = results.report(new RunResult.RunFailed(runId, RunFailureCause.WORKER_FAILED.name(), DETAIL,
                RunFailureCause.WORKER_FAILED.isRetryable(), null, List.of()));
        if (!published) {
            return;
        }
        claims.claim(runId, OrphanWatchdog.REAP_SLOT);
        leases.preserve(runId);
    }

    private static void guarded(String runId, String failure, Runnable step) {
        try {
            step.run();
        } catch (RuntimeException e) {
            LOG.warnf(e, "run %s: the worker stops and this review run was not ended cleanly: %s", runId, failure);
        }
    }
}
