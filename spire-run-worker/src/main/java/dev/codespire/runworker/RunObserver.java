package dev.codespire.runworker;

import dev.codespire.contract.event.RunCredentialObserved;
import dev.codespire.contract.event.RunEventRecord;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import java.util.Map;

/**
 * What the launcher tells its caller while a run happens.
 *
 * <p>Three positional lambdas is where positions stop reading, and the third one arrived carrying a
 * fact the caller had previously been GUESSING — which is the more important reason this exists. The
 * dispatcher used to re-derive "was the sandbox destroyed" from the run's wire result, and a review
 * found four paths where the guess was wrong in the leaking direction: an init-container failure that
 * the Docker arm deliberately leaves behind, a salvage that throws after the publisher reported a
 * push failure, a {@code destroy} that itself throws, and anything escaping the observation loop. On
 * each, a sandbox holding a live model credential survived with nothing recording that it existed.
 *
 * <p>The launcher knows. So the launcher says, and the caller acts on knowledge rather than on
 * inference from a wire type that cannot carry a worker-internal fact.
 *
 * <p><b>The default is that the unit survives.</b> {@link #unitReleased()} is called only where a
 * teardown has actually succeeded, so every path nobody thought about leaks a lease row rather than a
 * container. A stale row costs one reconcile against the daemon; a missing row costs a credential
 * nobody can find.
 */
public interface RunObserver {

    /** One line of the run's live transcript. */
    void event(RunEventRecord record);

    /**
     * The sandbox exists, and this is its own id.
     *
     * <p>Called once, the instant {@code create} returns and before the run is observed, so a run
     * that then hangs is still findable. Not called at all when no unit was created.
     *
     * <p>{@code notes} is handed over at the same moment because it is the same fact: the run's
     * transcript now has a numbering authority, and anything wanting to add a line to that run must
     * go through it rather than counting for itself. See {@link RunNotes}.
     */
    void unitCreated(String unitId, RunNotes notes);

    /** Asked right before the sandbox is created. An implementation throws when this run may no longer start one. */
    default void beforeUnit() {
        // any run may start
    }

    /**
     * The unit to create, asked after {@link RunLauncher} saved the one it was given. What is only here is in no saved unit:
     * a link to the build store. An implementation throws when the unit cannot start.
     */
    default RunUnitSpec startUnit(RunUnitSpec saved) {
        return saved;
    }

    /**
     * The agent has ended: from here the run has its own result, and nobody else's. Told right after the salvage, before
     * the log readers and the proxies' records are read.
     */
    default void agentEnded() {
        // nothing
    }

    /**
     * The run's result is decided, and the unit is stopped or removed next. A removed unit names no run any more, so a
     * worker that stops from here on waits for the result.
     */
    default void resultDecided() {
        // nothing
    }

    /**
     * Whether the agent's work may still be published, asked after {@link #agentEnded()} on an arm that publishes late:
     * false once somebody cancelled the run or a stopping worker answered for it.
     */
    default boolean mayPublish() {
        return true;
    }

    /**
     * What a held build's gate gets beside its own environment, so that it can send the build to a build store. Asked right
     * before the gate starts, on an arm that gates after the agent. An implementation does not throw: a build that cannot be
     * sent is still a good build.
     *
     * @param seen is told why, when nothing can be sent
     * @return secrets, for that one container; empty when nothing is sent
     */
    default Map<String, String> storeEnvironment(StoreReport seen) {
        return Map.of();
    }

    /**
     * Whether somebody else has ended this run and keeps its sandbox as the evidence of it, or the worker stops
     * and the run's result is not out yet. The launcher then destroys nothing: see {@link ReadOnlyRunShutdown}.
     */
    default boolean unitIsKept() {
        return false;
    }

    /**
     * Whether the worker stops and leaves this run as a killed process would ({@link RunRegistry#isAbandoned}). The
     * launcher asks after each of its waits, and then decides nothing and touches nothing ({@link WorkerStopped}).
     */
    default boolean isAbandoned() {
        return false;
    }

    /**
     * The last step before a decided unit is parked or removed. A held build may send its work to a build store here, so
     * this can take minutes.
     *
     * @param seen what the unit's containers said about an upload
     * @return the result, with the place of the work in it
     */
    default RunResult workKept(RunHandle handle, RunResult decided, StoreReport seen) {
        return decided;
    }

    /** The sandbox is gone: a teardown ran and returned. Never called when one was skipped or threw. */
    void unitReleased();

    /**
     * The model proxy saw the vendor's limit line for this run's credential. Called at most once, before the run's
     * terminal result, and never for a run whose proxy logged no limit line. An implementation must not throw.
     */
    void credentialObserved(RunCredentialObserved observed);

    /** Ignores everything. For a caller that only wants the terminal result. */
    RunObserver IGNORING = new RunObserver() {
        @Override
        public void event(RunEventRecord record) {
            // nothing
        }

        @Override
        public void unitCreated(String unitId, RunNotes notes) {
            // nothing
        }

        @Override
        public void unitReleased() {
            // nothing
        }

        @Override
        public void credentialObserved(RunCredentialObserved observed) {
            // nothing
        }
    };
}
