package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.harness.ReportedFailure;
import dev.codespire.runtime.Finalization;

import java.util.Optional;

/**
 * Shapes the interpreted result of a read-only unit, a work draft's or a review's, into its answer ({@link
 * ReadOnlyResults}), with the model proxy's view of the run. Any other unit's result passes through unchanged.
 */
final class ReadOnlyShaping {

    private ReadOnlyShaping() {
    }

    /** A unit's interpreted result, what was observed of it, and how long it worked. */
    record Interpreted(RunResult result, RunOutcomes.Observed observed, long activeWallSeconds) {
    }

    /**
     * A review or draft unit the cluster took away after its answer reached this worker, live or by the second read of
     * the publisher's log: the answer is delivered, as a run whose agent exited 0 (artyomsv/code-spire#555). The pod's
     * exit codes cannot tell a publisher killed before it printed from one killed after, so the answer in hand decides.
     * Any other lost unit stays lost: {@code SANDBOX_LOST}, and automatic restart runs it again. An agent that failed
     * on its own never reaches here: the arm reports its exit (salvaged with its code) even in a disrupted pod.
     */
    static Finalization keptAnswer(RunLauncher.Launch launch, PublisherOutcome outcome, Finalization finalization) {
        if (!finalization.vanished() || !PublisherReread.expectsAnswer(launch.wrapper())
                || !PublisherReread.hasAnswer(outcome)) {
            return finalization;
        }
        return Finalization.salvaged(0, "the agent handed over its answer before the sandbox was lost ("
                + finalization.detail() + ")");
    }

    static RunResult of(RunFailures failures, RunLauncher.Launch launch, Interpreted run) {
        RunOutcomes.Observed observed = run.observed();
        ReadOnlyResults.ModelProxyView proxy = new ReadOnlyResults.ModelProxyView(observed.modelProxy(),
                launch.modelCallPaths());
        ReportedFailure reported = launch.adapter().reported(observed.seen().summary());
        if (launch.wrapper() instanceof RunCommand.ExecuteWorkDraftRun draft) {
            // The named read-only branch (A1), decided before the launcher destroys the unit. A failed salvage returned
            // earlier, through the same unobserved ranking as any run, and preserves the unit for inspection.
            ReadOnlyResults.Left left = new ReadOnlyResults.Left(observed.outcome(), Optional.empty(), reported);
            return new ReadOnlyResults(failures, draft, proxy).of(run.result(), left, run.activeWallSeconds());
        }
        if (ReviewWrappers.reviewOf(launch.wrapper()) instanceof RunCommand.ExecuteReviewRun review) {
            // The same branch for a review's answer (harness reviews, step 4): its unit is destroyed like a draft's. The
            // harness's final message rides along, unless the agent tried the answer file: a reply that never did falls
            // back to it.
            ReadOnlyResults.Left left = new ReadOnlyResults.Left(observed.outcome(),
                    observed.seen().undeliveredMessage(), reported);
            return new ReadOnlyResults(failures, review, proxy).of(run.result(), left, run.activeWallSeconds());
        }
        return run.result();
    }
}
