package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.RuntimeType;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** The arm of {@link WorkRunWorkerTest}: it holds the unit of that test's one run and follows that test's fields. */
final class FakeHeldRuntime extends RunLauncherTest.FakeRuntime implements PublicationRuntime {
    private final WorkRunWorkerTest test;

    /** Whether the arm frees disks at all, and whether a removal works. */
    boolean canDrop = true;
    boolean drops = true;
    RuntimeException dropFails;

    /** Whether the disk still has the build of the test's run. Every other unit that is listed has its work. */
    boolean onDisk;

    /** Whether the agent of a build that is on the disk is gone: then it can be cloned and not published. */
    boolean isCut;

    /** Whether something of a unit still runs after a stop, and what is thrown in place of that answer. */
    boolean stillRuns;
    RuntimeException lookFails;

    /** Thrown in place of an answer about the disk, and in place of the list of units. */
    RuntimeException diskUnread;
    RuntimeException unitsUnread;

    FakeHeldRuntime(WorkRunWorkerTest test) {
        this.test = test;
    }

    @Override
    public RuntimeType type() {
        return RuntimeType.DOCKER;
    }

    @Override
    public List<RunHandle> discoverUnits() {
        if (unitsUnread != null) {
            throw unitsUnread;
        }
        List<RunHandle> units = new ArrayList<>();
        if (test.present) {
            units.add(new RunHandle(test.command.runId(), "TEST-unit"));
        }
        if (test.alsoPresent != null) {
            units.add(new RunHandle(test.alsoPresent, "TEST-previous-unit"));
        }
        return units;
    }

    @Override
    public boolean hasLiveProcess(RunHandle run) {
        if (lookFails != null) {
            throw lookFails;
        }
        return stillRuns;
    }

    @Override
    public boolean dropsKeptWork() {
        return canDrop;
    }

    @Override
    public boolean checkpointReadable(RunHandle run) {
        if (diskUnread != null) {
            throw diskUnread;
        }
        return onDisk || !run.runId().equals(test.command.runId());
    }

    @Override
    public boolean isWholeOnDisk(RunHandle run) {
        return checkpointReadable(run) && !isCut;
    }

    @Override
    public boolean dropKeptWork(RunHandle run, PublicationKey key) {
        assertEquals(test.command.work().publicationKey(), key.value());
        test.events.add("drop");
        if (dropFails != null) {
            throw dropFails;
        }
        return drops;
    }

    @Override
    public boolean publicationHeld(RunHandle run) {
        return (test.present || test.volumesSurvive) && test.held;
    }

    @Override
    public VerifyRun verifyHeld(RunHandle run, PublicationKey key, VerifyUnitSpec spec, BooleanSupplier mayContinue) {
        throw new AssertionError("TEST verify was not expected");
    }

    @Override
    public void removeVerify(RunHandle run, UUID attempt) {
        // No check ran here, so there is nothing to remove.
    }

    @Override
    public RunHandle createHeld(RunUnitSpec spec, PublicationKey key) {
        throw new AssertionError("TEST publication must not create a build");
    }

    @Override
    public Finalization publishHeld(RunHandle run, PublicationKey key, UUID attempt, RunUnitSpec spec, Consumer<String> lines,
                                    BooleanSupplier allowed) {
        test.publications++;
        assertEquals("publishing", test.state, "The durable claim must precede publisher IO");
        assertEquals(test.command.work().publicationKey(), key.value());
        assertEquals(test.permit.permit().deliveryAttemptId(), attempt);
        test.cleanedDuringPublish = LiveSecrets.clean("token=TEST-current-publisher-secret");
        if (allowed.getAsBoolean()) {
            test.publisherLines.forEach(lines);
        } else {
            lines.accept("{\"event\":\"failed\",\"cause\":\"PUBLICATION_CANCELLED\"}");
        }
        if (test.lateCancel) {
            test.cancelled = true;
        }
        return test.finalization;
    }

    @Override
    public void destroyHeld(RunHandle run, PublicationKey key) {
        test.events.add("destroy");
        assertNotNull(test.terminal, "Record final evidence before deleting the workspace");
        test.deletions++;
        test.present = false;
    }
}
