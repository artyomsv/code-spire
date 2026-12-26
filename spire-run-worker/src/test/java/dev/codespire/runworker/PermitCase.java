package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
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
        assertEquals("ready", rowOf(held).state());
        assertTrue(declined.isDeclined(permit));
        assertEquals(List.of(returned(permit)), reportedOf(held));
        assertEquals(List.of(), owners);
        assertTheSiblingPublishes(later(permit));
    }

    void assertTheSiblingPublishes(RunCommand.PublishWorkRun one) {
        controlOf(other.worker).onControl(one);
        assertEquals(List.of(other.leases.ownerId()), owners);
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }
}
