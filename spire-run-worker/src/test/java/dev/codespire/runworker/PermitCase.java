package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.contract.work.WorkPublicationPermit;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;

/** One permit for a build that waits: the first worker ends, and its sibling lives. */
abstract class PermitCase extends TwoWorkersPublicationCase {

    RunCommand.ExecuteWorkRun held;

    RunCommand.PublishWorkRun permit;

    @BeforeEach
    void aPermit() {
        held = waiting();
        permit = permitOf(held);
    }

    void stops() {
        fixture.builds.registry.stop();
    }

    /** As Docker: the row has the mark of a started publisher, and the arm keeps nothing. */
    void theMarkIsInTheRow() {
        fixture.runtime.isUnitKept = false;
        fixture.runtime.takesBack = attempt -> { };
    }

    /** The build waits, nothing was published, and the sibling publishes with the next permit. */
    void assertGivenBack() {
        assertGivenBack(RunWorkStoreUnavailable.PUBLISHER_NOT_READY);
    }

    void assertGivenBackAfterAFault() {
        assertGivenBack(RunWorkStoreUnavailable.FAULT_BEFORE_THE_CLAIM);
    }

    private void assertGivenBack(String cause) {
        assertEquals("ready", rowOf(held).state());
        assertTrue(declined.isDeclined(permit));
        assertEquals(List.of(FakeDeclinedPermits.reportOf(permit, cause)), reportedOf(held));
        assertEquals(List.of(), owners);
        assertTheSiblingPublishes(later(permit));
    }

    /** The next list works again, and so do those of the sibling, which has the same arm. */
    void theFirstListFails() {
        fixture.runtime.duringTheList = () -> {
            fixture.runtime.duringTheList = () -> { };
            throw new IllegalStateException("TEST daemon away");
        };
    }

    /** The same permit with less time. */
    RunCommand.PublishWorkRun endingIn(Duration life) {
        WorkPublicationPermit whole = permit.permit();
        return permit.withPermit(new WorkPublicationPermit(whole.work(), whole.deliveryAttemptId(), whole.head(),
                whole.issuedAt(), Instant.now().plus(life), whole.protectedPaths()));
    }

    void assertTheSiblingPublishes(RunCommand.PublishWorkRun one) {
        controlOf(other.worker).onControl(one);
        assertEquals(List.of(other.leases.ownerId()), owners);
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }
}
