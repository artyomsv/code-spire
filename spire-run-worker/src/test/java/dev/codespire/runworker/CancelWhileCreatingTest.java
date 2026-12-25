package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.PublicationKey;
import dev.codespire.runtime.PublicationRuntime;
import dev.codespire.runtime.RunHandle;
import dev.codespire.runtime.RunUnitSpec;
import dev.codespire.runtime.VerifyRun;
import dev.codespire.runtime.VerifyUnitSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * A cancel for a run that is not registered here, on an arm that holds publications. Which unit it stops is the arm's
 * answer: one that reads a cancel mark while it creates says every unit, one whose stopped containers are the hold says
 * a held unit only.
 */
class CancelWhileCreatingTest {
    private static final String RUN_ID = "run::github:TEST-acme/app:TEST-cancel:1";
    private static final RunCommand.CancelRun CANCEL = new RunCommand.CancelRun(RUN_ID, "TEST stop");
    private static final RunHandle CREATING = new RunHandle(RUN_ID, "TEST-anchor");

    /** Holds publications; {@code held} says which units carry a hold. */
    private static class HoldingRuntime extends RunControlListenerTest.FakeRuntime implements PublicationRuntime {
        final List<RunHandle> units = new ArrayList<>();
        final List<RunHandle> held = new ArrayList<>();

        @Override
        public List<RunHandle> discoverUnits() {
            return List.copyOf(units);
        }

        @Override
        public boolean publicationHeld(RunHandle handle) {
            return held.contains(handle);
        }

        @Override
        public RunHandle createHeld(RunUnitSpec spec, PublicationKey binding) {
            throw new AssertionError("a cancel creates nothing");
        }

        @Override
        public Finalization publishHeld(RunHandle handle, PublicationKey binding, UUID permitId, RunUnitSpec publication,
                                        Consumer<String> lines, BooleanSupplier mayStart) {
            throw new AssertionError("a cancel publishes nothing");
        }

        @Override
        public void destroyHeld(RunHandle handle, PublicationKey binding) {
            throw new AssertionError("a cancel releases nothing");
        }

        @Override
        public VerifyRun verifyHeld(RunHandle handle, PublicationKey binding, VerifyUnitSpec spec,
                                    BooleanSupplier mayContinue) {
            throw new AssertionError("a cancel verifies nothing");
        }

        @Override
        public void removeVerify(RunHandle handle, UUID attemptId) {
            throw new AssertionError("a cancel verifies nothing");
        }
    }

    /** As the cluster arm: its create reads the unit's cancel mark, so the cancel must set it for any unit. */
    private static final class MarkReadingRuntime extends HoldingRuntime {
        @Override
        public boolean cancelsWhileCreating(RunHandle handle) {
            return true;
        }
    }

    private static RunControlListener listener(HoldingRuntime runtime) {
        RunControlListener listener = new RunControlListener();
        listener.hand = new WorkInHand();
        listener.runtime = runtime;
        listener.registry = new RunRegistry();
        listener.claims = new RunControlListenerTest.FakeClaims();
        return listener;
    }

    @Test
    void anArmThatReadsACancelMarkStopsAUnitThatIsNotHeld() {
        MarkReadingRuntime runtime = new MarkReadingRuntime();
        runtime.units.add(new RunHandle("run::github:TEST-acme/app:TEST-other:1", "TEST-other-anchor"));
        runtime.units.add(CREATING);

        listener(runtime).onControl(CANCEL);

        assertEquals(List.of(CREATING), runtime.cancelled);
    }

    @Test
    void anArmWhoseContainersAreTheHoldLeavesAUnitThatIsNotHeld() {
        HoldingRuntime runtime = new HoldingRuntime();
        runtime.units.add(CREATING);

        listener(runtime).onControl(CANCEL);

        assertEquals(List.of(), runtime.cancelled);
    }

    @Test
    void anArmWhoseContainersAreTheHoldStopsAHeldUnit() {
        HoldingRuntime runtime = new HoldingRuntime();
        runtime.units.add(CREATING);
        runtime.held.add(CREATING);

        listener(runtime).onControl(CANCEL);

        assertEquals(List.of(CREATING), runtime.cancelled);
    }
}
