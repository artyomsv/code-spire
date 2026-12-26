package dev.codespire.runworker;

import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeCapabilities;
import dev.codespire.runtime.RuntimeType;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import jakarta.enterprise.inject.Alternative;
import jakarta.inject.Singleton;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The arm of a whole worker in a test ({@link BuildSlotsCase}): each agent and each check works until the test ends it.
 * An interrupted one answers as a kill does and clears the interrupt, which is the hardest case for the caller: nothing
 * else tells it that the worker stops. A unit is known by its run, a check by its attempt.
 */
@Alternative
@Singleton
public class BlockingArm extends RunLauncherTest.FakeRuntime implements PublicationRuntime {

    private static final String PUSHED = "{\"event\":\"pushed\",\"ref\":\"refs/heads/spire/TEST-build\"}";

    /** At another commit than the base, as a build that changed something has. */
    private static final String CHECKPOINT =
            HeldRunLauncherTest.CHECKPOINT.replace(HeldRunLauncherTest.HEAD, HeldBuildFixture.HEAD);

    private static final int KILLED = 137;

    /** What the daemon lists. */
    final Set<String> units = ConcurrentHashMap.newKeySet();

    /** The agents and checks that work now. */
    final Set<String> working = ConcurrentHashMap.newKeySet();

    /** Each agent and check that ever worked, in order. */
    final List<String> started = new CopyOnWriteArrayList<>();

    final List<String> interrupted = new CopyOnWriteArrayList<>();

    /** Each call that stops, removes, parks or publishes something. */
    final List<String> touched = new CopyOnWriteArrayList<>();

    /** The threads that waited here, so a test can wait until each has ended. */
    final Map<String, Thread> threads = new ConcurrentHashMap<>();

    /** Runs inside each removal of a unit, before it takes effect. */
    volatile Runnable duringDestroy = () -> { };

    /** Runs before a unit is there. */
    volatile Runnable duringCreate = () -> { };

    /** Runs when the units are listed. */
    volatile Runnable duringTheList = () -> { };

    /** Runs while the publisher of a permit works. */
    volatile Runnable duringPublication = () -> { };

    private final Set<String> held = ConcurrentHashMap.newKeySet();

    private final Map<String, CountDownLatch> ends = new ConcurrentHashMap<>();

    private int mostAtOnce;

    synchronized int mostAtOnce() {
        return mostAtOnce;
    }

    void end(String id) {
        ends.computeIfAbsent(id, unknown -> new CountDownLatch(1)).countDown();
    }

    void forgetEverything() {
        List.of(units, working, threads.keySet(), held, ends.keySet()).forEach(Set::clear);
        List.of(started, interrupted, touched).forEach(List::clear);
        duringDestroy = () -> { };
        duringCreate = () -> { };
        duringTheList = () -> { };
        duringPublication = () -> { };
        synchronized (this) {
            mostAtOnce = 0;
        }
    }

    private synchronized void begins(String id) {
        threads.put(id, Thread.currentThread());
        working.add(id);
        mostAtOnce = Math.max(mostAtOnce, working.size());
        started.add(id);
    }

    /** @return the exit code: 0 when the test ended it */
    private int works(String id) {
        begins(id);
        try {
            ends.computeIfAbsent(id, unknown -> new CountDownLatch(1)).await();
            return 0;
        } catch (InterruptedException stopped) {
            interrupted.add(id);
            return KILLED;
        } finally {
            working.remove(id);
        }
    }

    @Override
    public RuntimeType type() {
        return RuntimeType.DOCKER;
    }

    @Override
    public RuntimeCapabilities capabilities() {
        return new RuntimeCapabilities(false, true, false, true, true, false);
    }

    @Override
    public RunHandle create(RunUnitSpec spec) {
        duringCreate.run();
        units.add(spec.runId());
        return new RunHandle(spec.runId(), "TEST-unit");
    }

    @Override
    public RunHandle createHeld(RunUnitSpec spec, PublicationKey key) {
        held.add(spec.runId());
        return create(spec);
    }

    @Override
    public void attach(RunHandle handle, LogChannel channel, Consumer<String> lines) {
        if (channel == LogChannel.PUBLISHER) {
            lines.accept(held.contains(handle.runId()) ? CHECKPOINT : PUSHED);
        }
    }

    @Override
    public Finalization salvage(RunHandle handle) {
        return Finalization.salvaged(works(handle.runId()), "TEST exited");
    }

    @Override
    public boolean hasLiveProcess(RunHandle handle) {
        return false;
    }

    @Override
    public void cancel(RunHandle handle) {
        touched.add("cancel " + handle.runId());
        end(handle.runId());
    }

    @Override
    public void destroy(RunHandle handle) {
        touched.add("destroy " + handle.runId());
        duringDestroy.run();
        units.remove(handle.runId());
    }

    @Override
    public void park(RunHandle handle) {
        touched.add("park " + handle.runId());
    }

    @Override
    public List<RunHandle> discoverUnits() {
        duringTheList.run();
        return units.stream().map(id -> new RunHandle(id, "TEST-unit")).toList();
    }

    @Override
    public boolean publicationHeld(RunHandle handle) {
        return true;
    }

    @Override
    public Finalization publishHeld(RunHandle handle, PublicationKey key, UUID permit, RunUnitSpec spec,
            Consumer<String> lines, BooleanSupplier mayStart) {
        touched.add("publish " + handle.runId());
        duringPublication.run();
        lines.accept(PUSHED);
        return Finalization.salvaged(0, "TEST exited");
    }

    @Override
    public void destroyHeld(RunHandle handle, PublicationKey key) {
        touched.add("destroy-held " + handle.runId());
        units.remove(handle.runId());
    }

    @Override
    public VerifyRun verifyHeld(RunHandle handle, PublicationKey key, VerifyUnitSpec spec, BooleanSupplier mayContinue) {
        VerifyRun.Check check = new VerifyRun.Check(works(spec.attemptId().toString()), 5, List.of());
        return new VerifyRun(HeldBuildFixture.HEAD, VerifyRun.Prepare.PREPARED, List.of(check), false);
    }

    @Override
    public void removeVerify(RunHandle handle, UUID attempt) {
        touched.add("remove-verify " + handle.runId());
    }
}
