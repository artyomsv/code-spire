package dev.codespire.runworker;

import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import java.util.List;
import org.jboss.logging.Logger;

/**
 * What the {@link OrphanWatchdog} finds of a publication whose worker is gone. A publisher that runs after its agent
 * needs no worker to finish, so the work may be on the forge although the run was never reported: calling that run
 * SANDBOX_LOST would invite a second one beside the push.
 */
record AbandonedPublication(PublishEnd end, PublisherOutcome outcome) {

    private static final Logger LOG = Logger.getLogger(AbandonedPublication.class);

    /** A read that fails answers "still at work", so the unit is left for the next sweep and nothing is lost. */
    static AbandonedPublication of(RunRuntime runtime, RunHandle unit) {
        PublisherOutcome outcome = new PublisherOutcome();
        try {
            return new AbandonedPublication(runtime.abandonedPublication(unit, outcome::accept), outcome);
        } catch (RuntimeException e) {
            LOG.warnf("its publication could not be read (%s); the unit is left for the next sweep",
                    e.getClass().getSimpleName());
            return new AbandonedPublication(PublishEnd.running(), outcome);
        }
    }

    boolean isRunning() {
        return end.state() == PublishEnd.State.RUNNING;
    }

    /**
     * The run's result. Usage is unknown in every one, and stays unknown: nothing here measured what the agent spent, and
     * a zero would price a reclaimed run as free.
     *
     * @param lostDetail what to say of a run that has no publication of its own: SANDBOX_LOST, which is retryable, because
     *                   a replica eviction says nothing about the work
     */
    RunResult resultOf(String runId, String lostDetail) {
        if (end.state() == PublishEnd.State.BESIDE) {
            return failed(runId, RunFailureCause.SANDBOX_LOST, lostDetail, null);
        }
        if (end.state() == PublishEnd.State.NOT_STARTED) {
            return failed(runId, RunFailureCause.SANDBOX_LOST, "the worker was lost before the agent's work was published, and"
                    + " nothing was pushed: " + end.reason(), false);
        }
        if (!outcome.publicationReported()) {
            return failed(runId, RunFailureCause.SALVAGE_FAILED, "the worker was lost while the agent's work was published, and"
                    + " it is not known whether it was pushed: " + end.reason(), null);
        }
        if (outcome.pushedRef().isEmpty() && !outcome.refused() && outcome.failureCause().isPresent()) {
            return failed(runId, RunFailureCause.of(outcome.failureCause().orElseThrow()), outcome.failureDetail(),
                    outcome.pushed());
        }
        return new RunResult.RunFinished(runId, outcome.pushedRef().orElse(null), outcome.changedPaths(), outcome.blocked(),
                null, true, List.of());
    }

    private static RunResult failed(String runId, RunFailureCause cause, String detail, Boolean pushed) {
        return PushFacts.of(new RunResult.RunFailed(runId, cause.name(), RunFailures.clip(detail), cause.isRetryable(), null,
                List.of()), pushed);
    }
}
