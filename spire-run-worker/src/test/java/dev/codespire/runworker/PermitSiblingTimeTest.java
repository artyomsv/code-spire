package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * How long a drained worker leaves a permit to a living one. A sibling that needs longer each time, for a slow build store for
 * example, would never deliver beside a worker that always waits the same time.
 */
@QuarkusTest
class PermitSiblingTimeTest extends PermitCase {

    private final List<Duration> waits = new CopyOnWriteArrayList<>();

    @BeforeEach
    void waitsAreWrittenDown() {
        fixture.builds.handBacks.pause = waits::add;
    }

    /** @return the next permit of the delivery */
    private RunCommand.PublishWorkRun after(int returned, String cause) {
        RunCommand.PublishWorkRun next = permit;
        for (int i = 0; i < returned; i++) {
            assertTrue(other.worker.builds.declined.decline(next, cause)); // Any worker's answer counts.
            next = later(next);
        }
        return next;
    }

    private Duration waited() {
        return waits.stream().reduce(Duration.ZERO, Duration::plus);
    }

    @Test
    void theWaitDoublesWithEachPermitThatCameBack() {
        RunCommand.PublishWorkRun third = after(2, RunWorkStoreUnavailable.PUBLISHER_NOT_READY);
        isDrained();

        controlOf(fixture).onControl(third);

        assertEquals(Collections.nCopies(4, PermitHandBack.SIBLING_FIRST), waits, "in parts, so that it sees a stop");
        assertTrue(declined.isDeclined(third));
    }

    /** The permit has 60 seconds. The rest is for the give-back and for its report. */
    @Test
    void theWaitIsAtMostHalfOfWhatIsLeftOfThePermit() {
        RunCommand.PublishWorkRun next = after(6, RunWorkStoreUnavailable.PUBLISHER_NOT_READY);
        isDrained();

        controlOf(fixture).onControl(next);

        assertTrue(waited().compareTo(Duration.ofSeconds(30)) <= 0, waited().toString());
        assertTrue(waited().compareTo(Duration.ofSeconds(16)) > 0, waited().toString());
        assertTrue(declined.isDeclined(next));
    }

    /** The store was silent for every worker, so none of them was too slow. */
    @Test
    void aPermitThatCameBackForASilentStoreChangesNothing() {
        RunCommand.PublishWorkRun third = after(2, null);
        isDrained();

        controlOf(fixture).onControl(third);

        assertEquals(List.of(PermitHandBack.SIBLING_FIRST), waits);
    }

    /** Nor was one too slow when the runtime or the database was away. */
    @Test
    void aPermitThatCameBackAfterAFaultChangesNothing() {
        RunCommand.PublishWorkRun third = after(2, RunWorkStoreUnavailable.FAULT_BEFORE_THE_CLAIM);
        isDrained();

        controlOf(fixture).onControl(third);

        assertEquals(List.of(PermitHandBack.SIBLING_FIRST), waits);
    }

    @Test
    void aStoppingWorkerHasNoTimeForMoreThanTheFirstWait() {
        RunCommand.PublishWorkRun third = after(2, RunWorkStoreUnavailable.PUBLISHER_NOT_READY);
        stops();

        controlOf(fixture).onControl(third);

        assertEquals(List.of(PermitHandBack.SIBLING_FIRST), waits);
        assertTrue(declined.isDeclined(third));
    }

    /** The rest is for the give-back and for its report. */
    @Test
    void theWaitIsAtMostHalfOfWhatIsLeftOfTheStop() {
        fixture.builds.deadline.budget = Duration.ofSeconds(4);
        stops();

        controlOf(fixture).onControl(permit);

        assertTrue(waited().compareTo(Duration.ofSeconds(2)) <= 0, waited().toString());
        assertTrue(declined.isDeclined(permit));
    }

    /** The database may be closed by then. */
    @Test
    void nothingIsDeclinedWhenTheStopIsOverAfterTheWait() {
        fixture.builds.handBacks.pause =
                wait -> fixture.builds.deadline.nanoTime = () -> System.nanoTime() + Duration.ofMinutes(1).toNanos();
        stops();

        controlOf(fixture).onControl(permit);

        assertFalse(declined.isDeclined(permit));
        assertEquals("ready", rowOf(held).state());
    }

    @Test
    void aStopEndsALongWait() {
        RunCommand.PublishWorkRun third = after(2, RunWorkStoreUnavailable.PUBLISHER_NOT_READY);
        fixture.builds.handBacks.pause = wait -> {
            waits.add(wait);
            stops();
        };
        isDrained();

        controlOf(fixture).onControl(third);

        assertEquals(List.of(PermitHandBack.SIBLING_FIRST), waits);
        assertTrue(declined.isDeclined(third));
    }
}
