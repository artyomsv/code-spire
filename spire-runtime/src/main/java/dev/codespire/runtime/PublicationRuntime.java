package dev.codespire.runtime;

import java.util.UUID;
import java.util.function.Consumer;

/** Optional runtime capability for retaining a built workspace until trusted publication is permitted. */
public interface PublicationRuntime extends RunRuntime {
    record Observation(RunHandle handle, PublicationKey binding, UUID permitId, RunUnitSpec spec) {
        public Observation {
            var publisher = spec.publisher();
            if (!handle.runId().equals(spec.runId()) || !publisher.environment().containsKey("SPIRE_OBSERVE_HEAD")
                    || publisher.environment().containsKey("SPIRE_PERMITTED_HEAD"))
                throw new IllegalArgumentException("Reconciliation requires a read-only publisher");
            spec = spec.withPublisher(new ContainerSpec(publisher.image(), publisher.argv(),
                    publisher.environment(), java.util.List.of(), publisher.entrypoint()));
        }
    }

    /** Read the destination after an uncertain publication. No permit or write may be supplied. */
    default void reconcileHeld(Observation request, Consumer<String> lines) {
        throw new UnsupportedOperationException("This runtime cannot reconcile a publication");
    }

    /** Stamp the hold on every resource before starting any part, including a partial init failure. */
    RunHandle createHeld(RunUnitSpec spec,PublicationKey binding);

    /** Read trusted runtime metadata, independently of worker memory or lease availability. */
    boolean publicationHeld(RunHandle handle);

    /**
     * Create or observe this permit's publisher, with no init or agent execution.
     * A repeated permit observes the same publisher instance, including after worker restart.
     * The caller commits its claim before invoking this operation and supplies validated configuration.
     */
    default Finalization publishHeld(RunHandle handle,PublicationKey binding,UUID permitId,
                                    RunUnitSpec publication,Consumer<String> lines) {
        return publishHeld(handle,binding,permitId,publication,lines,()->true);
    }

    /** Recheck durable cancellation around publisher creation/start; an existing exited instance is observed. */
    Finalization publishHeld(RunHandle handle,PublicationKey binding,UUID permitId,
                             RunUnitSpec publication,Consumer<String> lines,java.util.function.BooleanSupplier mayStart);

    /**
     * Called once a held build's result is decided and its proxies' records are read, where an ordinary unit would be
     * destroyed. An arm whose held unit is more than its kept work removes the rest here, every credential included, and
     * throws when something stays: such a unit is not held. The default keeps everything, as an arm does whose stopped
     * containers are the hold.
     */
    default void park(RunHandle handle) {
        // everything is kept
    }

    /** Only a held publication is stopped by a cancel that finds it unregistered: any other unit is stopped once its create returns. */
    @Override
    default boolean cancelsWhileCreating(RunHandle handle) {
        return publicationHeld(handle);
    }

    /**
     * Whether a build may start from this held unit's checkpoint. Asked of a unit that was discovered, before the build
     * that reads it is launched. The default says yes: where the kept containers are the unit, a discovered unit has its
     * work. An arm whose unit can be found without the work it kept says no for such a unit.
     */
    default boolean checkpointReadable(RunHandle handle) {
        return true;
    }

    /** A hold can survive loss of the unit. Check the retained checkpoint before reporting availability. */
    default boolean publicationRetained(RunHandle handle, PublicationKey binding) {
        return publicationHeld(handle) && checkpointReadable(handle);
    }

    /** Explicit release by the owning control plane; ordinary destroy must refuse held resources. */
    void destroyHeld(RunHandle handle,PublicationKey binding);

    /**
     * Checks a held build with a verify unit (M4): a prepare container rebuilds the checkpoint in a new volume,
     * then each check runs in turn until one fails or the time limit passes. It reads the kept unit and changes
     * nothing in it. Every verify resource carries the run id, the hold label, role {@code verify} and the
     * attempt id, so a hold, a cancel and a takeover reach it with the build.
     *
     * @param mayContinue asked before each check; false stops the sequence (a revoked hold)
     */
    VerifyRun verifyHeld(RunHandle handle,PublicationKey binding,VerifyUnitSpec spec,java.util.function.BooleanSupplier mayContinue);

    /** Removes one verify attempt's containers and volume. Idempotent: an absent resource is already removed. */
    void removeVerify(RunHandle handle,UUID attemptId);
}
