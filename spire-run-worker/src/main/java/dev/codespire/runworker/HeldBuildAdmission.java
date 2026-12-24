package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** Whether a claimed held build may start: the last questions before anything of it is made. */
final class HeldBuildAdmission {
    private final WorkRunWorker worker;

    HeldBuildAdmission(WorkRunWorker worker) {
        this.worker = worker;
    }

    /**
     * The result of a build that starts nothing: cancelled, refused by the runtime, its checkpoint gone, no lease taken,
     * or a check of the build it starts from that would not end.
     *
     * @param checks the checks that its claim said must end first
     */
    Optional<RunResult> refusal(RunCommand.ExecuteWorkRun command, List<UUID> checks) {
        if (isStopped(command)) {
            return cancelled(command);
        }
        // A runtime that cannot hold this build (M5), a first one or one that continues: refused before any lease or unit.
        Optional<String> laneRefusal = worker.runtime.refusalOf(HeldLaneWork.of(command));
        if (laneRefusal.isPresent()) {
            return failed(command, RunFailureCause.BAD_COMMAND, laneRefusal.orElseThrow());
        }
        // A plan step never falls back to the base (M4 slice 3, A2): nothing is launched and nothing is bought.
        CheckpointStart start = new CheckpointStart(worker.runtime, worker.stored);
        if (start.isOfAnotherArm(command)) {
            return failed(command, RunFailureCause.RUNTIME_UNAVAILABLE, CheckpointStart.OF_ANOTHER_ARM);
        }
        if (start.isUnanswered(command)) {
            return failed(command, RunFailureCause.RUNTIME_UNAVAILABLE,
                    "The build store that has the checkpoint gave no answer; nothing was started");
        }
        if (start.gone(command)) {
            return failed(command, RunFailureCause.CHECKPOINT_MISSING, "The checkpoint this plan step starts from is gone");
        }
        if (!worker.leases.take(command.runId())) {
            return failed(command, RunFailureCause.WORKER_FAILED, "No lease was taken; the held build was not started");
        }
        // Last, because it may wait: the lease says meanwhile that this build is alive.
        return checks.isEmpty() ? Optional.empty() : afterTheChecks(command, checks);
    }

    private Optional<RunResult> afterTheChecks(RunCommand.ExecuteWorkRun command, List<UUID> checks) {
        if (!worker.users.end(command.execution().startFromRunId(), checks, HeldBuildUsers.LIMIT)) {
            return Optional.of(HeldBuildUsers.inUse(command.runId()));
        }
        // Asked again: the wait can be minutes, and no unit exists yet that a stop could have reached.
        return isStopped(command) ? cancelled(command) : Optional.empty();
    }

    private boolean isStopped(RunCommand.ExecuteWorkRun command) {
        return worker.claims.taken(command.runId(), RunDispatcher.CANCEL_SLOT) || worker.store.revoked(command);
    }

    private Optional<RunResult> cancelled(RunCommand.ExecuteWorkRun command) {
        return failed(command, RunFailureCause.CANCELLED, "Cancelled before the held build started");
    }

    private Optional<RunResult> failed(RunCommand.ExecuteWorkRun command, RunFailureCause cause, String detail) {
        return Optional.of(worker.failures.of(command.execution(), cause.name(), detail));
    }
}
