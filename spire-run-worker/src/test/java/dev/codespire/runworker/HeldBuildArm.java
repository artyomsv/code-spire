package dev.codespire.runworker;

import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.HeldPublish;
import dev.codespire.runtime.HeldStart;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeType;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The runtime of {@link HeldBuildFixture}. Its checks run until they are removed, as a pod does; one that {@code passes} names
 * ends at once.
 */
final class HeldBuildArm extends RunLauncherTest.FakeRuntime implements PublicationRuntime {
    /** The runs that it lists, and what happened: both belong to the fixture. */
    final List<String> ids;
    final List<String> events;
    final Map<UUID, CountDownLatch> live = new ConcurrentHashMap<>();
    final Set<UUID> passes = ConcurrentHashMap.newKeySet();
    final List<UUID> removals = new CopyOnWriteArrayList<>();
    volatile boolean removalFails;
    /** Runs inside each removal, before it takes effect. */
    volatile Consumer<UUID> duringRemoval = attempt -> { };
    /** Runs while the publisher of a permit works. */
    volatile Runnable duringPublication = () -> { };
    /** Runs in the arm before it asks whether a publisher may start: what it does until then can take long. */
    volatile Runnable beforeTheMark = () -> { };
    /** Whether an earlier call started the publisher, so that it is only read. */
    volatile boolean isPublisherHere;
    /** The last line of the publisher, which is told whether a new one may start. */
    volatile Function<Boolean, String> publisher = mayStart -> HeldBuildFixture.PUSHED;
    /** Runs when a permit is taken back. An arm that cannot do it has none. */
    volatile Consumer<UUID> takesBack;
    /** Runs while the kept work of a build is removed. */
    volatile Runnable duringDestroy = () -> { };
    /** Whether this arm keeps a unit, and the mark of a publication on it, for a build that a store has. */
    volatile boolean isUnitKept = true;
    volatile boolean isListed = true;
    /** Runs when the arm is asked for its units. */
    volatile Runnable duringTheList = () -> { };
    /** The daemon does not answer when it is asked for its units. */
    volatile boolean listFails;
    volatile boolean isWhole = true;
    volatile boolean isPublisherGone;
    /** Runs when the arm is asked whether a publisher is gone. */
    volatile Runnable beforeThePublisherIsLookedFor = () -> { };
    /** What the worker answered when a publisher was about to start. */
    final List<Boolean> marks = new CopyOnWriteArrayList<>();
    /** Whether a publisher that is not here might be made. */
    final List<Boolean> mayBeMade = new CopyOnWriteArrayList<>();
    /** Runs when the arm is asked for the hold of a listed unit. */
    volatile Runnable beforeTheHold = () -> { };
    /** What a check that did not pass exits with: the code of a kill, as on Docker for a removed container. */
    volatile int exitCode = 137;
    /** Runs while the arm stops a unit. */
    volatile Runnable duringStop = () -> { };
    /** Whether something of a unit still runs after a stop. */
    volatile boolean isLive;
    /** Whether a listed unit carries its hold. */
    volatile boolean isHeld = true;
    /** Whether the disk of a listed unit is here. A publisher alone has none. */
    volatile boolean isCheckpointHere = true;
    /** Runs when the arm is asked for that disk. */
    volatile Runnable beforeTheCheckpoint = () -> { };
    /** Whether it frees the disk of a build that a store has. */
    volatile boolean freesDisks;
    /** The checks that it lists for each unit. */
    final List<UUID> checksHere = new CopyOnWriteArrayList<>();
    /** The daemon does not answer when it is asked for that disk. */
    volatile boolean checkpointFails;

    HeldBuildArm(List<String> ids, List<String> events) {
        this.ids = ids;
        this.events = events;
    }

    /** The arm that the test profile's stores write on a build. */
    @Override public RuntimeType type() { return RuntimeType.DOCKER; }

    @Override public List<RunHandle> discoverUnits() {
        duringTheList.run();
        if (listFails) throw new IllegalStateException("TEST daemon away");
        return isListed ? ids.stream().map(id -> new RunHandle(id, "TEST-unit")).toList() : List.of();
    }

    @Override public void cancel(RunHandle run) {
        super.cancel(run);
        duringStop.run();
    }

    @Override public boolean hasLiveProcess(RunHandle run) { return isLive; }
    @Override public boolean unitOutlivesItsWork() { return isUnitKept; }
    @Override public boolean dropsKeptWork() { return freesDisks; }
    @Override public boolean dropKeptWork(RunHandle run, PublicationKey key) { return freesDisks; }
    @Override public boolean checkpointReadable(RunHandle run) {
        beforeTheCheckpoint.run();
        if (checkpointFails) throw new IllegalStateException("TEST daemon away");
        return isCheckpointHere;
    }

    @Override public List<UUID> verifiesHere(RunHandle run) { return List.copyOf(checksHere); }

    @Override public boolean isWholeOnDisk(RunHandle run) { return isWhole; }

    @Override public boolean publisherGone(RunHandle run, UUID permit) {
        beforeThePublisherIsLookedFor.run();
        return isPublisherGone;
    }

    /** Asks as both real arms do: for the mark right before a publisher that it starts, and never for one that is here. */
    @Override public Finalization publishHeld(RunHandle run, HeldPublish publish) {
        if (isPublisherHere) {
            publish.start().found().run();
        } else if (!isStarted(publish.start())) {
            return Finalization.faulted("TEST no publisher was started");
        }
        return publishHeld(run, publish.binding(), publish.permitId(), publish.publication(), publish.lines(),
                publish.start().allowed());
    }

    /** @return false when the caller refused the mark. A publisher that is not allowed says so itself */
    private boolean isStarted(HeldStart start) {
        if (!isUnitKept) {
            mayBeMade.add(start.mayBeMade().getAsBoolean());
        }
        beforeTheMark.run();
        if (!start.allowed().getAsBoolean()) {
            return true;
        }
        boolean isMarked = start.marked().getAsBoolean();
        if (!isUnitKept) {
            marks.add(isMarked);
        }
        return isMarked;
    }

    @Override public VerifyRun verifyHeld(RunHandle run, PublicationKey key, VerifyUnitSpec spec, BooleanSupplier mayContinue) {
        if (passes.contains(spec.attemptId())) {
            return new VerifyRun(HeldBuildFixture.HEAD, VerifyRun.Prepare.PREPARED, List.of(new VerifyRun.Check(0, 5, List.of())), false);
        }
        CountDownLatch check = live.get(spec.attemptId());
        if (check != null) { // Null when it was removed before it could wait.
            HeldBuildFixture.await(check);
        }
        return new VerifyRun(HeldBuildFixture.HEAD, VerifyRun.Prepare.PREPARED, List.of(new VerifyRun.Check(exitCode, 5, List.of())), false);
    }

    @Override public void removeVerify(RunHandle run, UUID attempt) {
        removals.add(attempt);
        duringRemoval.accept(attempt);
        if (removalFails) {
            throw new IllegalStateException("TEST daemon refused");
        }
        CountDownLatch check = live.remove(attempt);
        if (check != null) {
            events.add("check removed");
            check.countDown();
        }
    }

    @Override public RunHandle createHeld(RunUnitSpec spec, PublicationKey key) {
        throw new AssertionError("the fake launcher creates no unit");
    }

    @Override public boolean publicationHeld(RunHandle run) {
        beforeTheHold.run();
        return isHeld;
    }

    @Override public Finalization publishHeld(RunHandle run, PublicationKey key, UUID permit, RunUnitSpec spec,
            Consumer<String> lines, BooleanSupplier mayStart) {
        events.add("published with " + live.size() + " checks");
        duringPublication.run();
        String said = publisher.apply(mayStart.getAsBoolean());
        said.lines().forEach(lines);
        boolean isStarted = !said.contains("PUBLICATION_CANCELLED");
        return isStarted ? Finalization.salvaged(0, "TEST exited") : Finalization.faulted("TEST not started");
    }

    @Override public boolean takesBackPermits() { return takesBack != null; }
    @Override public void takeBackPermit(RunHandle run, PublicationKey key, UUID permit) { takesBack.accept(permit); }

    @Override public void destroyHeld(RunHandle run, PublicationKey key) {
        events.add("destroyed with " + live.size() + " checks");
        duringDestroy.run();
    }
}
