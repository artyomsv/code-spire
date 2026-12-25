package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** A build in one worker that starts from a build whose check runs in another. */
@QuarkusTest
class TwoWorkersBuildTest extends TwoWorkersCase {

    /** A removed container exits with 137. Only the row can tell the check's worker that the sibling removed it. */
    @Test
    void aBuildInOneWorkerEndsTheCheckInTheOther() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        Future<?> checking = startsChecking(check);

        other.worker.build(fixture.retryOf(held));

        checking.get(30, TimeUnit.SECONDS);
        assertEquals(List.of("check started", "check removed", "launched with 0 checks"), fixture.events.subList(0, 3));
        assertEquals(COULD_NOT_RUN, reasonOf(check));
    }

    @Test
    void aBuildWaitsForASiblingsCheckThatHasMadeNothing() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        fixture.beforeTheFirstObject = new CountDownLatch(1);
        Future<?> checking = threads.submit(() -> fixture.check(check));
        HeldBuildFixture.await(fixture.checkClaimed);
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(held);

        Future<?> building = threads.submit(() -> other.worker.build(retry));
        until(() -> fixture.runtime.removals.size() > 1);
        assertEquals(List.of(), fixture.events, "a removal that found nothing proves nothing");
        fixture.beforeTheFirstObject.countDown();

        building.get(30, TimeUnit.SECONDS);
        checking.get(30, TimeUnit.SECONDS);
        assertEquals(List.of("check started", "check removed", "launched with 0 checks"), fixture.events.subList(0, 3));
    }

    /** Only recovery judges a dead owner. A build that waits says that the build it starts from is in use. */
    @Test
    void aBuildNeverEndsTheRowOfADeadOwner() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        verifies.claim(check);
        ownerIsDead(held.runId());
        limit = Duration.ofMillis(300);
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(held);

        other.worker.build(retry);

        assertEquals(HeldBuildUsers.IN_USE, failureOf(retry).detail());
        assertTrue(lists(verifies, check), "its row still runs");
        assertFalse(isReported(check));
    }
}
