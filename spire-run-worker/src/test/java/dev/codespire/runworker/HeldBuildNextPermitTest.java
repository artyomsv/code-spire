package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunHandle;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The row of a permit that was given back, on the real tables: what the next permit and the next worker make of it. */
@QuarkusTest
class HeldBuildNextPermitTest extends HeldBuildCase {
    private final List<UUID> takenBack = new ArrayList<>();
    private RunCommand.ExecuteWorkRun held;
    private RunCommand.PublishWorkRun permit;

    @BeforeEach
    void aBuildWithAPermit() {
        fixture.runtime.takesBack = takenBack::add;
        held = fixture.waiting();
        permit = permitOf(held);
    }

    /** As a worker leaves it that dies before it asks the arm. */
    private void givenBack(RunCommand.PublishWorkRun claimed) {
        assertTrue(publications.claim(claimed));
        assertTrue(declined.giveBack(claimed));
    }

    /** Its publisher may have pushed. What a recovery observes is such a row too. */
    @Test
    void aPermitThatIsBeingPublishedIsNeverTakenFromTheArm() {
        givenBack(permit);
        assertTrue(publications.claim(later(permit)));

        declined.clearGivenBack(held.runId(), (binding, attempt) -> takenBack.add(attempt));
        new HeldPublication(fixture.builds, fixture.runtime).publish(rowOf(held), new RunHandle(held.runId(), "TEST-unit"));

        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
        assertEquals(List.of(), takenBack);
    }

    /** It read the row before it had the lock, and the next permit was claimed meanwhile: that publisher may push. */
    @Test
    void aRemovalThatComesLateLeavesTheNextPermitsPublisher() throws Exception {
        givenBack(permit);
        Future<?> removal;
        try (LockHolder holder = new LockHolder(held)) {
            removal = threads.submit(() -> declined.clearGivenBack(held.runId(), (binding, attempt) -> takenBack.add(attempt)));
            until(() -> holder.waiting() == 1);
            execute("UPDATE runworker.work_run SET state='publishing' WHERE run_id=?", held.runId());
        }

        removal.get(30, TimeUnit.SECONDS);
        assertEquals(List.of(), takenBack);
    }

    @Test
    void theNextWorkerClearsWhatADeadOneLeft() {
        givenBack(permit);

        fixture.builds.publish(later(permit));

        assertEquals(List.of(permit.permit().deliveryAttemptId()), takenBack);
        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    @Test
    void aBuildWithoutAnEarlierPermitAsksTheArmNothing() {
        fixture.builds.publish(permit);

        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
        assertEquals(List.of(), takenBack);
    }

    @Test
    void anArmThatTakesNothingBackIsNotAskedTo() {
        givenBack(permit);
        fixture.runtime.takesBack = null;

        fixture.builds.publish(later(permit));

        assertInstanceOf(RunResult.RunFinished.class, rowOf(held).terminal());
    }

    @Test
    void theReportOfAWorkerThatDiedIsSent() {
        givenBack(permit);

        fixture.builds.flushResults();

        assertTrue(fixture.reported.contains(FakeDeclinedPermits.reportOf(permit)));
    }

    /** No other permit may ever be declined, so a give-back must remove the old rows itself. */
    @Test
    void aGiveBackForgetsOldPermits() throws SQLException {
        givenBack(permit);
        RunCommand.PublishWorkRun waits = permitOf(fixture.waiting());
        assertTrue(declined.decline(waits)); // Before the other one is old: this removes old rows too.
        execute("UPDATE runworker.work_publication_declined SET expires_at=now()-interval '2 days',reported_at=now()"
                + " WHERE run_id=?", held.runId());

        givenBack(later(permit));

        assertFalse(declined.isDeclined(permit));
        assertTrue(declined.isDeclined(waits), "it is not old");
        assertTrue(declined.isDeclined(later(permit)));
    }

    /** Every change of a held build waits for its lock, and a give-back is one. */
    @Test
    void aGiveBackWaitsForTheLockOfTheBuild() throws Exception {
        assertTrue(publications.claim(permit));
        Future<Boolean> returned;
        try (LockHolder holder = new LockHolder(held)) {
            returned = threads.submit(() -> declined.giveBack(permit));
            until(() -> holder.waiting() == 1);
            assertEquals("publishing", rowOf(held).state());
        }

        assertTrue(returned.get(30, TimeUnit.SECONDS));
        assertEquals("ready", rowOf(held).state());
    }
}
