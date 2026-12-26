package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.WorkRunBinding;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The sweep that releases work nobody can publish any more: what it removes, and what it may record. */
class HeldRetentionTest {
    private static final Duration WEEK = Duration.ofDays(7);

    /** Everything the sweep did, in order. */
    private final List<String> events = new ArrayList<>();
    /** The runs whose unit is on this worker's host. */
    private final Set<String> heldHere = new HashSet<>();
    /** The rows of this worker's host: a unit of one of them that is not found is gone. */
    private final Set<String> ofThisHost = new HashSet<>();
    private final List<WorkRunStore.Held> due = new ArrayList<>();
    /** Not "destroyFails": the fake arm below inherits a field of that name, which would hide this one. */
    private RuntimeException removalFails;
    private Duration asked;
    /** A row that a build started from after the list was read. */
    private final Set<String> noLongerDue = new HashSet<>();

    private final HeldRetention sweep = new HeldRetention();

    /** Every method the sweep reaches is answered here: the parent's would open a database. */
    private final HeldReleases releases = new HeldReleases() {
        @Override
        public List<WorkRunStore.Held> due(Duration retention) {
            asked = retention;
            return List.copyOf(due);
        }

        @Override
        public boolean stillDue(String runId) {
            return !noLongerDue.contains(runId);
        }
    };

    /** Every method the sweep reaches is answered here: the parent's would open a database. */
    private final WorkRunStore store = new WorkRunStore() {
        @Override
        public boolean released(String runId) {
            boolean isRecorded = heldHere.contains(runId) || ofThisHost.contains(runId);
            events.add((isRecorded ? "released " : "not released ") + runId);
            return isRecorded;
        }
    };

    /** An older worker's rows get their host first. How is proven by {@link HeldHostsTest}. */
    private int named;

    private final class Arm extends RunLauncherTest.FakeRuntime implements PublicationRuntime {
        @Override
        public boolean publicationHeld(RunHandle handle) {
            return heldHere.contains(handle.runId());
        }

        @Override
        public void destroyHeld(RunHandle handle, PublicationKey binding) {
            events.add("destroy " + handle.runId());
            if (removalFails != null) {
                throw removalFails;
            }
        }

        @Override
        public RunHandle createHeld(RunUnitSpec spec, PublicationKey binding) {
            throw new AssertionError("a sweep creates nothing");
        }

        @Override
        public Finalization publishHeld(RunHandle handle, PublicationKey binding, UUID permitId, RunUnitSpec publication,
                                        Consumer<String> lines, BooleanSupplier mayStart) {
            throw new AssertionError("a sweep publishes nothing");
        }

        @Override
        public VerifyRun verifyHeld(RunHandle handle, PublicationKey binding, VerifyUnitSpec spec,
                                    BooleanSupplier mayContinue) {
            throw new AssertionError("a sweep verifies nothing");
        }

        @Override
        public void removeVerify(RunHandle handle, UUID attemptId) {
            throw new AssertionError("a sweep verifies nothing");
        }
    }

    @BeforeEach
    void wire() {
        sweep.store = store;
        sweep.releases = releases;
        sweep.runtime = new Arm();
        sweep.retention = WEEK;
        sweep.hosts = new HeldHosts() {
            @Override
            int nameOldRows() {
                return ++named;
            }
        };
        sweep.leases = new WorkspaceLeases() {
            @Override
            public void release(String id) {
                events.add("lease " + id);
            }
        };
    }

    private static WorkRunStore.Held row(String id) {
        RunCommand.ExecuteRun execution = new RunCommand.ExecuteRun(id, new RepoRef("TEST-work", "app"),
                "https://forge.example.test/TEST-work/app.git", "main", "b".repeat(40), "spire/TEST-held",
                "TEST instruction", "TEST-harness", "TEST-model", "TEST-image", List.of(), 60, "TEST-scm", "TEST-harness");
        RunCommand.ExecuteWorkRun build = new RunCommand.ExecuteWorkRun(execution,
                new WorkRunBinding("TEST-work", 1, UUID.randomUUID(), "c".repeat(64)));
        return new WorkRunStore.Held(build, null, "TEST-unit", "finished", null, null, null, Instant.now());
    }

    @Test
    void aUnitThatIsFoundIsRemovedAndOnlyThenRecorded() {
        due.add(row("TEST-run-old"));
        heldHere.add("TEST-run-old");

        sweep.sweep();

        assertEquals(List.of("destroy TEST-run-old", "released TEST-run-old", "lease TEST-run-old"), events);
        assertEquals(WEEK, asked);
    }

    @Test
    void aRemovalThatFailsRecordsNothingAndTheNextRowIsStillLookedAt() {
        due.add(row("TEST-run-stuck"));
        due.add(row("TEST-run-next"));
        heldHere.add("TEST-run-stuck");
        ofThisHost.add("TEST-run-next");
        removalFails = new IllegalStateException("TEST daemon unavailable");

        sweep.sweep();

        assertEquals(List.of("destroy TEST-run-stuck", "released TEST-run-next", "lease TEST-run-next"), events);
    }

    /** A retry claimed a build that starts from this one while the sweep was at an earlier row. */
    @Test
    void aRowABuildHasStartedFromSinceTheListWasReadIsLeft() {
        due.add(row("TEST-run-needed"));
        heldHere.add("TEST-run-needed");
        noLongerDue.add("TEST-run-needed");

        sweep.sweep();

        assertEquals(List.of(), events);
    }

    /** This worker's host held it and it is not there: recorded as gone, so the row stops coming back. */
    @Test
    void aUnitOfThisHostThatIsGoneIsRecordedWithoutARemoval() {
        due.add(row("TEST-run-gone"));
        ofThisHost.add("TEST-run-gone");

        sweep.sweep();

        assertEquals(List.of("released TEST-run-gone", "lease TEST-run-gone"), events);
    }

    /** Another host holds it: this worker cannot see the unit, so it cannot know. */
    @Test
    void aUnitThisWorkerCannotSeeIsNeitherRemovedNorRecorded() {
        due.add(row("TEST-run-elsewhere"));

        sweep.sweep();

        assertEquals(List.of("not released TEST-run-elsewhere"), events);
    }

    @Test
    void aRetentionOfZeroKeepsEverythingAndAsksNothing() {
        due.add(row("TEST-run-old"));
        heldHere.add("TEST-run-old");
        sweep.retention = Duration.ZERO;

        sweep.sweep();

        assertEquals(List.of(), events);
        assertTrue(asked == null, "the store was asked for builds to release");
        assertEquals(1, named, "the other passes need the host of a row too");
    }

    @Test
    void anArmThatHoldsNoBuildsSweepsNothing() {
        sweep.runtime = new RunLauncherTest.FakeRuntime();

        sweep.sweep();

        assertTrue(asked == null, "the store was asked for builds to release");
    }
}
