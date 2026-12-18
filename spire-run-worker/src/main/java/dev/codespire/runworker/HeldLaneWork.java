package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.LaneWork;

/** Which kind of build lane work a held build is, for an arm that runs a first build and not one that continues. */
final class HeldLaneWork {
    private HeldLaneWork() {
    }

    static LaneWork of(RunCommand.ExecuteWorkRun command) {
        RunCommand.ExecuteRun execution = command.execution();
        // A land fix merges its pull request's base, and only a build on the item's own existing branch may.
        boolean continued = execution.startFromRunId() != null || execution.existingBranch();
        return continued ? LaneWork.CONTINUED_BUILD : LaneWork.HELD_BUILD;
    }
}
