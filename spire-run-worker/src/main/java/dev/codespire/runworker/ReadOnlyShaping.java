package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;

/**
 * Shapes the interpreted result of a read-only unit, a work draft's or a review's, into its answer ({@link
 * ReadOnlyResults}), with the model proxy's view of the run. Any other unit's result passes through unchanged.
 */
final class ReadOnlyShaping {

    private ReadOnlyShaping() {
    }

    /** A unit's interpreted result, what was observed of it, and when its active time began. */
    record Interpreted(RunResult result, RunOutcomes.Observed observed, long activeStarted) {
    }

    static RunResult of(RunFailures failures, RunLauncher.Launch launch, Interpreted run) {
        RunOutcomes.Observed observed = run.observed();
        ReadOnlyResults.ModelProxyView proxy = new ReadOnlyResults.ModelProxyView(observed.modelProxy(),
                launch.modelCallPaths());
        if (launch.wrapper() instanceof RunCommand.ExecuteWorkDraftRun draft) {
            // The named read-only branch (A1), decided before the launcher destroys the unit. A failed salvage returned
            // earlier, through the same unobserved ranking as any run, and preserves the unit for inspection.
            return new ReadOnlyResults(failures, draft, proxy).of(run.result(), observed.outcome(),
                    RunLauncher.wallSecondsSince(run.activeStarted()));
        }
        if (ReviewWrappers.reviewOf(launch.wrapper()) instanceof RunCommand.ExecuteReviewRun review) {
            // The same branch for a review's answer (harness reviews, step 4): its unit is destroyed like a draft's.
            return new ReadOnlyResults(failures, review, proxy).of(run.result(), observed.outcome(),
                    RunLauncher.wallSecondsSince(run.activeStarted()));
        }
        return run.result();
    }
}
