package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunHandle;
import io.quarkus.test.junit.QuarkusTest;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** A build that a build store has, on an arm that keeps nothing of it: its row alone says that it can be used here. */
@QuarkusTest
class HeldBuildWithoutUnitTest extends HeldBuildCase {
    private RunCommand.ExecuteWorkRun held;

    @BeforeEach
    void aBuildThatOnlyTheStoreHas() {
        held = fixture.waiting();
        fixture.runtime.isUnitKept = false;
        fixture.runtime.isListed = false;
        fixture.runtime.isWhole = false;
        isConfirmed(true);
    }

    private void isConfirmed(boolean isIt) {
        ((FakeStoredBuilds) fixture.builds.stored).isConfirmed = isIt;
    }

    private RunCommand.VerifyWork checked() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        fixture.runtime.passes.add(check.attemptId());
        fixture.check(check);
        return check;
    }

    @Test
    void aPermitPublishesIt() {
        fixture.builds.publish(permitOf(held));

        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    /** Its disk goes between the list of the units and the question about its hold. The permit must still be answered. */
    @Test
    void aPermitThatMeetsTheRemovalOfTheDiskPublishesIt() {
        fixture.runtime.isListed = true;
        fixture.runtime.isHeld = false;
        fixture.runtime.beforeTheHold = () -> fixture.runtime.isListed = false;

        fixture.builds.publish(permitOf(held));

        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    /** Whatever is here without a hold was made by nobody who may publish it. */
    @Test
    void aUnitThatStaysWithoutItsHoldIsNotPublished() {
        fixture.runtime.isListed = true;
        fixture.runtime.isHeld = false;

        fixture.builds.publish(permitOf(held));

        assertEquals("ready", rowOf(held).state());
    }

    /** Another arm may have it whole on its disk, and a store that did not confirm it has nothing. */
    @Test
    void aBuildThatNoStoreConfirmedIsNotTaken() {
        isConfirmed(false);

        fixture.builds.publish(permitOf(held));

        assertEquals("ready", rowOf(held).state());
        assertEquals("checkpoint_missing", fixture.reasonOf(checked()));
    }

    /** On the cluster the mark of a publication is on the unit, so without one nobody knows what was pushed. */
    @Test
    void anArmThatKeepsUnitsPublishesNoneWithoutIt() {
        fixture.runtime.isUnitKept = true;

        fixture.builds.publish(permitOf(held));

        assertEquals("ready", rowOf(held).state());
    }

    @Test
    void itIsChecked() {
        RunCommand.VerifyWork check = checked();

        assertTrue(fixture.checked.get(check.attemptId()).verification().passed());
        assertTrue(fixture.runtime.removals.contains(check.attemptId()));
    }

    /** Its check is no unit, so nothing lists it. */
    @Test
    void aHoldStopsWhatWorksOnIt() {
        fixture.builds.hold(new RunCommand.HoldWorkRun(held.runId(), held.work()));

        assertEquals(List.of(new RunHandle(held.runId(), held.runId())), fixture.runtime.cancelled);
    }

    @Test
    void aCancelStopsWhatWorksOnIt() {
        RunControlListener listener = new RunControlListener();
        listener.hand = new WorkInHand();
        listener.runtime = fixture.runtime;
        listener.registry = fixture.builds.registry;
        listener.claims = claims;

        listener.onControl(new RunCommand.CancelRun(held.runId(), "TEST cancellation"));

        assertEquals(List.of(new RunHandle(held.runId(), held.runId())), fixture.runtime.cancelled);
    }
}
