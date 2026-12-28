package dev.codespire.runtime;

import java.time.Duration;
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
     * Whether something of the unit still runs that {@link #cancel} would stop. A held build keeps its ended parts for
     * days, and this tells them from an abandoned process. It never decides on a stop. The answer after a stop decides
     * whether an abandoned build may be reported as over, so an arm that cannot say must throw. The default is the loud answer.
     */
    default boolean hasLiveProcess(RunHandle handle) {
        return true;
    }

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
     * The same for a build that may be in a build store: its publisher then has a {@link StoreLink} and mounts no disk of the
     * build. Every arm asks for the mark before each start ({@link HeldStart#marked}), also of a publisher that reads the disk.
     * The default is for an arm that cannot say when it starts one: for its caller there may be one from the call on.
     *
     * <p>A publication with neither a link nor a mount is only good to read a publisher that is there. It starts none.
     */
    default Finalization publishHeld(RunHandle handle, HeldPublish publish) {
        publish.start().found().run();
        return publishHeld(handle, publish.binding(), publish.permitId(), publish.publication(), publish.lines(),
                publish.start().allowed());
    }

    /**
     * Whether a build whose work is in a build store still needs something of its unit here. True for an arm that keeps the
     * permit of a publication on the unit. An arm that says no keeps nothing after {@link #dropKeptWork}: such a build is
     * known by its row alone, and the caller writes down where its publisher reads and that it starts.
     */
    default boolean unitOutlivesItsWork() {
        return true;
    }

    /**
     * Whether this permit's publisher is not here. Asked only where {@link #unitOutlivesItsWork} is false, and there the
     * caller's own mark says whether it had started.
     *
     * @throws RuntimeCallFailedException when the arm gives no answer, which is never "gone"
     */
    default boolean publisherGone(RunHandle handle,UUID permitId) {
        throw new UnsupportedOperationException("this arm knows its publishers by its unit");
    }

    /**
     * The longest {@link #publishHeld} may hold its caller for a build that is read from a build store, a pull of the
     * publisher image included. A link of that build must be good for as long.
     */
    default Duration storedPublishWindow() {
        return publishWindow();
    }

    /** Whether this arm can do {@link #takeBackPermit}. While it cannot, a publication that found no build is over. */
    default boolean takesBackPermits() {
        return false;
    }

    /**
     * Frees the unit of a permit whose publisher said that it could not get the build, and so pushed nothing. The next
     * permit then makes a new publisher. The caller has read that end, and has written down that this permit is over: a
     * publisher that may have pushed must never be made twice. A permit that the unit does not carry changes nothing.
     *
     * @throws IllegalStateException when the publisher has not ended
     */
    default void takeBackPermit(RunHandle handle, PublicationKey binding, UUID permitId) {
        throw new UnsupportedOperationException("this arm takes no permit back");
    }

    /**
     * Called once a held build's result is decided and its proxies' records are read, where an ordinary unit would be
     * destroyed. An arm whose held unit is more than its kept work removes the rest here, every credential included, and
     * throws when something stays: such a unit is not held. The default keeps everything, as an arm does whose stopped
     * containers are the hold.
     */
    default void park(RunHandle handle) {
        // everything is kept
    }

    /**
     * Runs the gate of a held build once more, when {@link #publish} ended {@link PublishEnd.State#UNREAD}. A gate changes
     * nothing, so the second one may answer for the first. It gets nothing for a build store. The arm first removes the first
     * gate and waits until it is gone; when that fails it starts none. Never for a publisher that pushes, because that one
     * may have pushed. Blocks for at most one more {@link #publishWindow()}.
     *
     * @param lines gets each line of the second gate
     */
    default PublishEnd gateAgain(RunHandle handle, Consumer<String> lines) {
        return PublishEnd.notStarted("this arm makes no second gate");
    }

    /**
     * Sends the work of a finished build to a build store, with a container that this arm starts after the agent's
     * container has ended. Called before {@link #park}, for a build that has work and whose own containers said nothing
     * about an upload. It removes nothing.
     *
     * @param environment what the upload command reads. It holds secrets: give it to that container only, and log none
     * @param lines       gets each line that the container writes
     * @return whether this arm has such a container; the default has none, and the build stays on the disk
     */
    default boolean storeKeptWork(RunHandle handle,java.util.Map<String,String> environment,Consumer<String> lines) {
        return false;
    }

    /** The longest {@link #storeKeptWork} may hold its caller. Zero for an arm that has no such container. */
    default Duration keepWindow() {
        return Duration.ZERO;
    }

    /**
     * Whether {@link #dropKeptWork} of this arm can remove anything. While it cannot, nobody asks a build store about the
     * builds it has only to keep their disks, and nobody asks one before a build starts from a checkpoint or is published:
     * such an arm reads its disk and nothing else. So an arm must be able to read a build from a store before it answers
     * true here. The default cannot.
     */
    default boolean dropsKeptWork() {
        return false;
    }

    /**
     * Removes the kept work of a build that a build store holds. An arm whose {@link #unitOutlivesItsWork} keeps the unit
     * findable and its hold; every other arm removes all of it. Idempotent: a caller that died before it wrote the answer
     * down asks again.
     *
     * @return whether the work is gone from this arm; the default removes nothing
     */
    default boolean dropKeptWork(RunHandle handle,PublicationKey binding) {
        return false;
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

    /** Retire a spent writer even when only the external store retains the checkpoint. */
    default void parkPublication(RunHandle handle, PublicationKey binding) {
        park(handle);
    }

    /** A store-only checkpoint on an arm that keeps its unit still needs the original binding. */
    default boolean publicationBound(RunHandle handle, PublicationKey binding) {
        return false;
    }

    /** A hold can survive loss of the unit. Check the retained checkpoint before reporting availability. */
    default boolean publicationRetained(RunHandle handle, PublicationKey binding) {
        return publicationBound(handle, binding) && checkpointReadable(handle);
    }

    /**
     * Whether this unit can be checked and published from its own disk. It may ask for more than {@link #checkpointReadable}:
     * an arm can need the ended containers of the build too.
     *
     * @throws RuntimeCallFailedException when the arm gives no answer, which is never "no"
     */
    default boolean isWholeOnDisk(RunHandle handle) {
        return checkpointReadable(handle);
    }

    /** Explicit release by the owning control plane; ordinary destroy must refuse held resources. */
    void destroyHeld(RunHandle handle,PublicationKey binding);

    /**
     * Checks a held build with a verify unit (M4): a prepare container rebuilds the checkpoint in a new volume,
     * then each check runs in turn until one fails or the time limit passes. It reads the kept unit and changes
     * nothing in it. Every verify resource carries the run id, the hold label, role {@code verify} and the
     * attempt id, so a hold, a cancel and a takeover reach it with the build.
     *
     * @param mayContinue asked before the first object is made and before each check; false stops the sequence (a revoked
     *                    hold, or a check that another worker took over)
     */
    VerifyRun verifyHeld(RunHandle handle,PublicationKey binding,VerifyUnitSpec spec,java.util.function.BooleanSupplier mayContinue);

    /**
     * The verify attempts of which something is here, for a build that is about to be removed with all its parts. A host that got
     * a new name has the checks of its old name too, and only this list shows them. The default is for an arm that has no
     * such host.
     */
    default java.util.List<UUID> verifiesHere(RunHandle handle) {
        return java.util.List.of();
    }

    /** Removes one verify attempt's containers and volume. Idempotent: an absent resource is already removed. */
    void removeVerify(RunHandle handle,UUID attemptId);
}
