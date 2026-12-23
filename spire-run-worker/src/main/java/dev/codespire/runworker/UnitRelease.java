package dev.codespire.runworker;

import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import org.jboss.logging.Logger;

/**
 * How {@link RunLauncher} stops or removes a unit: its agent stopped once the push gate refuses, and once the result is
 * decided the unit destroyed after a good salvage, or stopped and kept for inspection after a failed one. A held
 * build's unit is parked instead of destroyed, because publication resumes from it.
 *
 * <p>Every one is guarded: a fault here must not cost the run its outcome or its measured spend.
 */
final class UnitRelease {

    /** The launcher's category, so these lines read in its log as they always have. */
    private static final Logger LOG = Logger.getLogger(RunLauncher.class);

    private final RunRuntime runtime;
    private final String runId;

    UnitRelease(RunRuntime runtime, String runId) {
        this.runtime = runtime;
        this.runId = runId;
    }

    static final String NOT_PARKED = "The held build could not be parked: ";

    /**
     * A unit whose result is decided: its handle, who is told, how its agent ended, and what launched it.
     *
     * @param stored what its publisher said about the build store
     */
    record Ending(RunHandle handle, RunObserver observer, Finalization finalization, RunLauncher.Launch launch,
                  StoreReport stored) {
    }

    /**
     * What becomes of the unit now. Destroyed ONLY after salvage succeeded: a failed salvage preserves the unit so an
     * operator can read what the agent was doing, and throwing that away is the loss salvage prevents. A held build is
     * parked, whatever its result: its pods and credentials go, its work stays. Before that it is put in its build store,
     * which needs the work where the unit left it.
     *
     * <p>The last look for a stop: a run that is left keeps its unit, which is all that names it. From here the run has
     * its result, and it is said ({@link RunObserver#resultDecided}).
     *
     * @return the result, or the failure of a ready build that could not be parked
     */
    RunResult settle(Ending ending, RunResult decided, RunFailures failures) {
        RunResult result = ending.observer().workKept(ending.handle(), decided, ending.stored());
        WorkerStopped.check(ending.observer()::isAbandoned);
        ending.observer().resultDecided();
        if (!ending.finalization().salvaged()) {
            stopPreserved(ending.handle(), ending.finalization());
            return result;
        }
        if (ending.launch().work() == null) {
            destroy(ending.handle(), ending.observer());
            return result;
        }
        return parked(ending, result, failures);
    }

    /** A build that keeps a pod or a credential is not held, so it is not ready either. Its usage is kept. */
    private RunResult parked(Ending ending, RunResult result, RunFailures failures) {
        try {
            ((PublicationRuntime) runtime).park(ending.handle());
            return result;
        } catch (RuntimeException e) {
            LOG.errorf("run %s: the held build could not be parked (%s)", runId, e.getClass().getSimpleName());
            if (!(result instanceof RunResult.RunWorkReady ready)) {
                return result;
            }
            return failures.of(ending.launch().command(), "PUBLISHER_FAILED", NOT_PARKED + e.getMessage())
                    .withUsage(ready.tokenUsage());
        }
    }

    /**
     * Stop the agent once the push gate has refused this run.
     *
     * <p>A refusal terminates the PUBLISHER: it stops reading bundles and exits, and nothing
     * reaches the remote. The agent knows none of that and keeps working until it finishes or
     * its wall clock expires, buying model calls for work that can never be published — which is
     * the whole cost of the refusal falling on the operator rather than on the run.
     *
     * <p>Called from the publisher reader, so it runs the moment the refusal is read rather than
     * at salvage, when the money is already spent. The caller holds the once-only latch, because
     * the publisher keeps emitting lines after it refuses.
     */
    void stopAgent(RunHandle handle) {
        LOG.warnf("run %s: the push gate refused, so the agent is stopped rather than left to spend"
                + " its wall clock on work that cannot be published", runId);
        try {
            runtime.cancel(handle);
        } catch (RuntimeException e) {
            // Reported, not rethrown: this runs on the publisher's reader thread, and throwing
            // here would end that stream and lose the blocked paths the refusal is about to be
            // reported with. The wall clock remains the bound.
            LOG.errorf(e, "run %s: the agent could not be stopped after the gate refused (%s)",
                    runId, e.getClass().getSimpleName());
        }
    }

    /**
     * Guarded for the same reason {@link #stopPreserved} is, and the reason is sharper here: by this line the run's
     * outcome AND its measured spend are already decided, so a daemon blip during teardown would propagate out of
     * launch, be caught by the dispatcher, and rewrite a successful run as WORKER_FAILED with its usage dropped —
     * discarding exactly the charge the ledger exists to keep. A leaked unit is recoverable by its label; a discarded
     * result is not.
     */
    void destroy(RunHandle handle, RunObserver observer) {
        if (observer.unitIsKept()) {
            LOG.infof("run %s: its unit is left for the watchdog, because the worker is stopping", runId);
            return;
        }
        try {
            runtime.destroy(handle);
            // The ONE place a unit is known gone. Reporting it here rather than letting the
            // caller infer it from the result is what closed four leaking paths: an init
            // failure the arm deliberately leaves behind, a throwing salvage after a publisher
            // failure, this catch, and anything escaping the launcher's loop.
            observer.unitReleased();
        } catch (RuntimeException e) {
            LOG.warnf("run %s: the unit could not be destroyed (%s); it is labelled for cleanup"
                    + " and keeps its lease, because it is still there",
                    runId, e.getClass().getSimpleName());
        }
    }

    /**
     * Preserved, and STOPPED. That an overrun kills the agent is one arm's private promise, not something the SPI
     * states — and a run now reported finished makes an operator rely on it. cancel() is an idempotent kill, and the
     * publisher has already had its drain window inside salvage, so nothing is lost. A throwing cancel must not lose
     * the result.
     */
    void stopPreserved(RunHandle handle, Finalization finalization) {
        try {
            runtime.cancel(handle);
        } catch (RuntimeException e) {
            LOG.warnf("run %s: the preserved unit could not be stopped (%s)",
                    runId, e.getClass().getSimpleName());
        }
        LOG.warnf("run %s preserved for inspection: %s", runId, finalization.detail());
    }
}
