package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RuntimeCallFailedException;
import java.util.Optional;
import org.jboss.logging.Logger;

/**
 * Whether the checkpoint that a held build starts from can be read here, and what the build does when it cannot. A
 * plan step never falls back to the base (M4 slice 3, A2): nothing is launched and nothing is bought. A retried build
 * does: a refused build fails the item, and starting from the base keeps the retry the operator asked for.
 */
final class CheckpointStart {
    private static final Logger LOG = Logger.getLogger(CheckpointStart.class);

    /** Corrects a retry prompt that promised the previous build's commits, when they cannot be read here. */
    static final String BASE_FALLBACK_NOTE = "\n\nNote: the previous build's commits are not available, so this build"
            + " starts again from the base, not from its last commit. Make the whole change, then fix what the checks found.";

    private final RunRuntime runtime;

    CheckpointStart(RunRuntime runtime) {
        this.runtime = runtime;
    }

    /** A plan step's required start that cannot be read (decision 11). */
    boolean gone(RunCommand.ExecuteWorkRun command) {
        return command.checkpointRequired() && !isReadable(command.execution().startFromRunId());
    }

    /**
     * The command to launch: itself, or the same build from the base when a retry's checkpoint cannot be read. A plan
     * step's required start is never replaced: one that goes after {@link #gone} looked fails the launch instead.
     */
    RunCommand.ExecuteWorkRun readable(RunCommand.ExecuteWorkRun command) {
        String previous = command.execution().startFromRunId();
        if (previous == null || command.checkpointRequired() || isReadable(previous)) {
            return command;
        }
        LOG.warnf("run %s: the checkpoint of %s is gone; the retried build starts from the base", command.runId(), previous);
        return command.withExecution(command.execution().fromBaseInstead(BASE_FALLBACK_NOTE));
    }

    /** The unit is here, and its arm says that the work it kept is too. */
    private boolean isReadable(String runId) {
        Optional<RunHandle> unit = runtime.discoverUnits().stream()
                .filter(handle -> handle.runId().equals(runId)).findFirst();
        if (unit.isEmpty()) {
            return false;
        }
        return !(runtime instanceof PublicationRuntime publication) || keepsItsWork(publication, unit.get());
    }

    /**
     * An arm that could not answer has not said that the work is gone. The build is launched as it was asked for: the
     * arm looks again before it makes anything, and a fault there fails the launch as any failed create does. Thrown
     * from here it would leave the build with no result until recovery called it abandoned.
     */
    private static boolean keepsItsWork(PublicationRuntime publication, RunHandle unit) {
        try {
            return publication.checkpointReadable(unit);
        } catch (RuntimeCallFailedException unanswered) {
            LOG.warnf("run %s: its checkpoint could not be read (%s); the launch asks again", unit.runId(),
                    unanswered.getMessage());
            return true;
        }
    }
}
