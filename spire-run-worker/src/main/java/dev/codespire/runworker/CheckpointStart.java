package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunRuntime;
import dev.codespire.runtime.RuntimeCallFailedException;
import dev.codespire.secrets.WithoutText;
import java.util.Optional;
import org.jboss.logging.Logger;

/**
 * Whether the checkpoint that a held build starts from can be read here, and what the build does when it cannot. A
 * plan step never falls back to the base (M4 slice 3, A2): nothing is launched and nothing is bought. A retried build
 * does: a refused build fails the item, and starting from the base keeps the retry the operator asked for.
 *
 * <p>A build store counts only on an arm that frees disks ({@link PublicationRuntime#dropsKeptWork}). Every other arm
 * mounts the disk of the earlier build, so an object in a store does not help it.
 */
final class CheckpointStart {
    private static final Logger LOG = Logger.getLogger(CheckpointStart.class);

    /** Corrects a retry prompt that promised the previous build's commits, when they cannot be read here. */
    static final String BASE_FALLBACK_NOTE = "\n\nNote: the previous build's commits are not available, so this build"
            + " starts again from the base, not from its last commit. Make the whole change, then fix what the checks found.";

    static final String OF_ANOTHER_ARM = "Another runtime holds the build that this one starts from; nothing was started";

    private final RunRuntime runtime;

    private final StoredBuilds stored;

    CheckpointStart(RunRuntime runtime, StoredBuilds stored) {
        this.runtime = runtime;
        this.stored = stored;
    }

    /**
     * A build store has the checkpoint, and another arm holds that build. Its own workers may start from it. Here it is not
     * gone, so a retry does not start from the base for it.
     */
    boolean isOfAnotherArm(RunCommand.ExecuteWorkRun command) {
        String previous = command.execution().startFromRunId();
        return previous != null && readsStores() && stored.isOfAnotherArm(previous, runtime.type());
    }

    /**
     * The checkpoint is only in a build store, and that gives no answer. It may well be there, so it is not gone, and a
     * retry must not start from the base for it. A checkpoint that is still on the disk is read from there.
     */
    boolean isUnanswered(RunCommand.ExecuteWorkRun command) {
        String previous = command.execution().startFromRunId();
        return previous != null && readsStores() && !isOnDisk(command)
                && stored.askAgain(previous) == StoreAnswer.NO_ANSWER;
    }

    /** A plan step's required start that cannot be read (decision 11). */
    boolean gone(RunCommand.ExecuteWorkRun command) {
        return command.checkpointRequired() && !isReadable(command);
    }

    /**
     * The command to launch: itself, or the same build from the base when a retry's checkpoint cannot be read. A plan
     * step's required start is never replaced: one that goes after {@link #gone} looked fails the launch instead.
     */
    RunCommand.ExecuteWorkRun readable(RunCommand.ExecuteWorkRun command) {
        String previous = command.execution().startFromRunId();
        if (previous == null || command.checkpointRequired() || isReadable(command)) {
            return command;
        }
        LOG.warnf("run %s: the checkpoint of %s is gone; the retried build starts from the base", command.runId(), previous);
        return command.withExecution(command.execution().fromBaseInstead(BASE_FALLBACK_NOTE));
    }

    private boolean isReadable(RunCommand.ExecuteWorkRun command) {
        if (isOnDisk(command)) {
            return true;
        }
        if (!readsStores()) {
            return false;
        }
        return switch (stored.ask(command.execution().startFromRunId())) {
            // No answer after isUnanswered had one: the launch asks again, and fails if there is still none.
            case THERE, NO_ANSWER -> true;
            case MISSING, ON_DISK -> false;
        };
    }

    private boolean readsStores() {
        return runtime instanceof PublicationRuntime publication && publication.dropsKeptWork();
    }

    /**
     * The unit that the build starts from is here, and its arm says that the work it kept is too.
     *
     * <p>An arm that could not list its units, or could not say, has not said that the work is gone. The build is launched
     * as it was asked for: the arm looks again before it makes anything, and a fault there fails the launch as any failed
     * create does, so it can be tried again. Thrown from here it would leave the build with no result until recovery called
     * it abandoned.
     */
    private boolean isOnDisk(RunCommand.ExecuteWorkRun command) {
        String previous = command.execution().startFromRunId();
        try {
            Optional<RunHandle> unit = runtime.discoverUnits().stream()
                    .filter(handle -> handle.runId().equals(previous)).findFirst();
            return unit.isPresent() && keepsItsWork(unit.orElseThrow());
        } catch (RuntimeException unanswered) {
            LOG.warnf(shown(unanswered), "run %s: the checkpoint of %s could not be read; the launch asks again",
                    command.runId(), previous);
            return true;
        }
    }

    private boolean keepsItsWork(RunHandle previous) {
        return !(runtime instanceof PublicationRuntime publication) || publication.checkpointReadable(previous);
    }

    /** The text of an arm is safe to log. That of a client library is not. */
    private static RuntimeException shown(RuntimeException unanswered) {
        return unanswered instanceof RuntimeCallFailedException ? unanswered : WithoutText.of(unanswered);
    }
}
