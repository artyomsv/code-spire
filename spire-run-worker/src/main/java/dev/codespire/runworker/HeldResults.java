package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;

/**
 * Turns a held build's finished run into its one result: ready at the checkpoint the publisher held, or a publisher
 * failure when the work escaped the hold or no checkpoint was observed. A refused or unobserved run keeps the result
 * {@link RunLauncher} interpreted; only what its agent left is added to it here.
 */
final class HeldResults {

    static final String NO_CHECKPOINT = "The held build produced no observed checkpoint";

    private final RunFailures failures;

    private final RunCommand.ExecuteWorkRun work;

    /** @param work the held build, or null for a run that is none: its results are left as they are */
    HeldResults(RunFailures failures, RunCommand.ExecuteWorkRun work) {
        this.failures = failures;
        this.work = work;
    }

    /** @param activeWallSeconds how long the build worked, without its gate where that runs after the agent */
    RunResult of(RunResult.RunFinished finished, PublisherOutcome outcome, long activeWallSeconds) {
        RunCommand.ExecuteRun command = work.execution();
        if (finished.pushedRef() != null) {
            return failures.of(command, "PUBLISHER_FAILED",
                    "Publication escaped the initial hold at " + finished.pushedRef()).withUsage(finished.tokenUsage());
        }
        if (outcome.checkpointHead().isPresent() && !emptyRefused(outcome)) {
            return new RunResult.RunWorkReady(command.runId(), work.work(), outcome.checkpointHead().orElseThrow(),
                    finished.changedPaths(), finished.tokenUsage(), activeWallSeconds)
                    .withStepSummary(StepSummaries.from(outcome, failures.scrubFor(command)))
                    // Where it started, after any base fallback: the orchestrator compares it with the start it chose (A2).
                    .withStartFromHead(command.startFromHead())
                    .withEmpty(outcome.checkpointEmpty());
        }
        return failures.of(command, "PUBLISHER_FAILED", NO_CHECKPOINT)
                .withUsage(finished.tokenUsage());
    }

    /**
     * The final result of a build that failed or was refused, with the summary its agent wrote. Called last, on every path:
     * parking the unit or losing the agent can still replace the result decided before.
     */
    RunResult explained(RunResult result, PublisherOutcome outcome) {
        if (work == null) return result;
        return StepSummaries.attached(result, outcome, () -> failures.scrubFor(work.execution()));
    }

    /**
     * An empty checkpoint is a ready only for a plan step allowed to finish empty that started from the base (M4 slice 3,
     * decision 14, amendment 3). A run started from a checkpoint always bundles its start, so an empty line from one means
     * it wrote no bundle and holds nothing: it is today's idle build, no observed checkpoint, and its predecessor is kept.
     */
    private boolean emptyRefused(PublisherOutcome outcome) {
        return outcome.checkpointEmpty() && (!work.emptyAllowed() || work.execution().startFromHead() != null);
    }
}
