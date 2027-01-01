package dev.codespire.runtime;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;

/**
 * Where a run unit runs and how its life is controlled.
 *
 * <p>{@link #salvage} and {@link #destroy} are separate on purpose. Merging them is how completed
 * work gets thrown away: teardown is the step that cannot be undone, and it must never be the same
 * call as the one that decides whether there was anything worth keeping.
 *
 * <p>The salvage step is named {@code salvage} rather than {@code finalize}. An interface method
 * called {@code finalize} taking an argument is a legal overload of the {@link Object} method that
 * is deprecated for removal, which compiles and then confuses every reader and linter that meets
 * it — and the operation's own javadoc already called it salvage.
 */
public interface RunRuntime {

    RuntimeType type();

    RuntimeCapabilities capabilities();

    RunHandle create(RunUnitSpec spec);

    /** Streams one container's stdout line by line until it exits. */
    void attach(RunHandle handle, LogChannel channel, Consumer<String> lines);

    /**
     * One container's whole log, read once after it ended and before {@link #destroy}: a second look for a run whose
     * {@link #attach} ended before the publisher's answer reached it. Bounded by the arm. Empty when the unit is gone,
     * and from an arm that cannot read a finished log (the default).
     */
    default Optional<String> readLog(RunHandle handle, LogChannel channel) {
        return Optional.empty();
    }

    void cancel(RunHandle handle);

    /** Explicit stop or revocation. A watchdog sweep alone does not revoke a publication permit. */
    default void cancelRequested(RunHandle handle) {
        cancel(handle);
    }

    /**
     * Deliver a new instruction to a running agent.
     *
     * <p>No default, deliberately. A default that did nothing would let an arm silently swallow an
     * operator's instruction while the capability gate above it said the harness could be steered
     * — two layers each assuming the other checked. An arm that cannot do this throws, and the
     * caller is expected to have refused already.
     *
     * @throws UnsupportedOperationException where the runtime cannot reach a running agent's input
     */
    void steer(RunHandle handle, String instruction);

    /** Takes everything worth keeping, BEFORE {@link #destroy}. Never destroys anything itself. */
    Finalization salvage(RunHandle handle);

    void destroy(RunHandle handle);

    /**
     * Every host the unit's agent asked its egress proxy for, and whether the proxy let it through.
     *
     * <p>Read once, after {@link #salvage} and before the caller decides the result, and never followed: the proxy's
     * log is agent-controlled text, so the read is bounded and only well-formed host and port pairs come back.
     *
     * <p>Empty for a unit that ran with {@link EgressPolicy#OFF}, which has no proxy, and from an arm that places no
     * proxy at all.
     */
    default List<EgressAttempt> egressOf(RunHandle handle) {
        return List.of();
    }

    /**
     * What the unit's model proxy saw: its requests, the model calls the vendor refused with 401, and the paths it
     * refused itself. Read once, after salvage and before destroy, like {@link #egressOf}. {@link ModelProxyReport#NONE}
     * for a unit with no model proxy, and from an arm that cannot start one.
     */
    default ModelProxyReport modelProxyOf(RunHandle handle) {
        return ModelProxyReport.NONE;
    }

    /**
     * Why this runtime cannot run this kind of build lane work, or empty when it can. A runtime that cannot build says
     * so here, so a build is refused at the door and not after a unit fails to start.
     *
     * <p>The run worker refuses with this detail, as BAD_COMMAND and before any lease or unit. A verify is not a
     * {@link LaneWork}: it checks a held checkpoint, none exists where no held build can run, and it reports
     * {@code verify_could_not_run}.
     */
    default Optional<String> refusalOf(LaneWork work) {
        return Optional.empty();
    }

    /**
     * Whether a run that writes code, in a repository with no internet setting, keeps the open web that a deployment
     * whose egress mode is {@link EgressPolicy.Mode#REPORT} gives its agent, once a model proxy is the agent's only other
     * way out. True for an arm whose builds always had it. The default opens nothing.
     */
    default boolean keepsInstalledInternet() {
        return false;
    }

    /**
     * How much longer than the wall clock and {@link #drainWindow()} this arm may hold its caller for one run: the
     * bound on {@link #create} and any time the unit's own deadline adds before salvage gives up. The worker's ack
     * budget adds it. Zero for an arm whose wall clock already covers it.
     */
    default Duration unitHoldWindow() {
        return Duration.ZERO;
    }

    /**
     * How long this arm may wait for removals in one run of this kind, before the run's result is known to anybody else: of
     * a credential before the agent works, and of the unit in {@link #destroy}, or of what a held build does not keep. It is
     * in no other window. A drain of the worker counts it. A review is a {@link LaneWork#DRAFT} here. Zero for an arm whose
     * removals are single calls.
     */
    default Duration removalWindow(LaneWork work) {
        return Duration.ZERO;
    }

    /**
     * {@link #salvage} for a unit nobody watches any more. The orphan watchdog calls it for one unit after another, so
     * an arm that can stop a running agent here does, and answers at once: no result of that agent can be read, and
     * waiting for its wall clock would let it spend meanwhile. The default waits, as {@link #salvage} does.
     */
    default Finalization salvageAbandoned(RunHandle handle) {
        return salvage(handle);
    }

    /**
     * Every run unit this runtime currently holds, alive or exited, identified by its run id.
     *
     * <p><b>Named for what it returns, not for a judgement it cannot make.</b> It was
     * {@code discoverOrphans}, documented as "units that no live lease claims" — but a runtime has
     * no access to the lease store and never filtered anything. A name asserting a safety property
     * the code does not check is how a future caller skips the check, and here the check is the
     * only thing standing between a watchdog and a sibling replica's live hour-long run.
     *
     * <p>The caller intersects this with the lease store to decide what is actually an orphan.
     * See ARCHITECTURE §7.
     */
    List<RunHandle> discoverUnits();

    /**
     * Whether a cancel that finds this unit on the arm, and not registered with the worker, stops it. True for an arm
     * that builds a unit in steps and reads the unit's own cancel mark between them (the default): the cancel is what
     * stops the create.
     */
    default boolean cancelsWhileCreating(RunHandle handle) {
        return true;
    }

    /**
     * How long after its unit was described an init container may still read a link that the description holds: the image
     * pull and the clone. The default is the time that {@link #create} may take.
     */
    default Duration fetchWindow() {
        return unitHoldWindow();
    }

    /**
     * The longest {@link #salvage} may hold its caller after the agent is gone: the window the
     * publisher is given to finish its final bundle on its own before it is stopped. The worker's
     * ack budget adds it to the run's wall clock, and reads it from the arm rather than from a
     * constant of its own, so an arm that raises its window cannot silently outlive the channel —
     * the Docker arm's went 30s to 300s once and a guard that did not read it kept passing.
     */
    Duration drainWindow();

    /**
     * Run a pushing unit's publisher after its agent, on an arm that cannot run the two side by side, and follow it to
     * its end. Called once, after {@link #salvage} and before {@link #destroy}, and only when {@link #publishWindow()} is
     * not zero; such an arm is never asked to {@link #attach} to that unit's publisher. Blocks for at most that window.
     *
     * <p>An arm that published beside the agent (the default) does nothing.
     *
     * @param lateEnvironment what a held build's gate gets beside its own environment, so that it can send the build to a
     *                        build store; empty when it sends nothing. It holds secrets that are not part of the unit: give
     *                        them to that one container only, keep none, and log none
     */
    default PublishEnd publish(RunHandle handle, Map<String, String> lateEnvironment, Consumer<String> lines) {
        return PublishEnd.beside();
    }

    /** {@link #publish(RunHandle, Map, Consumer)} of a unit that sends nothing to a build store. */
    default PublishEnd publish(RunHandle handle, Consumer<String> lines) {
        return publish(handle, Map.of(), lines);
    }

    /**
     * What a publisher did whose worker is gone: {@link PublishEnd.State#RUNNING} while it works,
     * {@link PublishEnd.State#BESIDE} when the unit has none of its own, otherwise its lines and its end. The orphan
     * watchdog asks before it removes a unit, so a push nobody waited for is still reported. Never waits.
     */
    default PublishEnd abandonedPublication(RunHandle handle, Consumer<String> lines) {
        return PublishEnd.beside();
    }

    /**
     * The longest {@link #publish} may hold its caller; zero for an arm that publishes beside the agent. The worker's ack
     * budget adds it, and a worker that stops ends such a pushing run, because nobody would publish it afterwards.
     */
    default Duration publishWindow() {
        return Duration.ZERO;
    }

    /**
     * The labels an image carries, and the exact image they came from, fetching it first if this arm
     * does not hold it (M3.5 part M).
     *
     * <p>On this port rather than a new one because the registry credential lives here and nowhere
     * else: it authenticates a pull and must reach nothing but a pull. Reading an image's labels is the
     * one thing every arm must already be able to do, since it cannot start a unit otherwise — on Docker
     * by inspecting the image, on Kubernetes by reading the registry manifest.
     *
     * <p>A default that THROWS rather than answering empty. An empty map would read as "this image
     * declares nothing", which is a real answer with a real screen; an arm that cannot look at all is a
     * different fact and must not be mistaken for it.
     *
     * <p>Labels and pin come from ONE read. Two reads could straddle a rebuild under the same tag and
     * describe the models of one image while pinning another.
     *
     * @throws UnsupportedOperationException when this arm cannot read image metadata
     */
    default ImageDescription describeImage(String image) {
        throw new UnsupportedOperationException(type() + " cannot read image metadata");
    }

    /**
     * The images this arm keeps itself, for a check image that is in no registry. Empty when its units can run on a machine
     * that this process does not choose: such an arm pulls every image from a registry, by its digest.
     */
    default Optional<LocalImages> localImages() {
        return Optional.empty();
    }

    /**
     * The longest that one {@link #describeImage} may take. A run asks once, before its unit exists, so this is in no other
     * window. Zero for an arm that sets no limit to it.
     */
    default Duration describeWindow() {
        return Duration.ZERO;
    }
}
