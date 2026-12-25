package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RunHandle;
import dev.codespire.secrets.SecretScrub;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.logging.Filter;
import java.util.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** The row of a permit that was given back, on the real tables: what the next permit and the next worker make of it. */
@QuarkusTest
class HeldBuildNextPermitTest extends HeldBuildCase {
    private static final String SILENT = "{\"event\":\"failed\",\"cause\":\"STORE_UNAVAILABLE\",\"detail\":\"TEST\"}";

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
        assertTrue(declined.giveBack(claimed, null));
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

    /** Otherwise each build that waits in the store would be asked about in every pass, and hide the ones that need it. */
    @Test
    void aBuildThatWasClearedLeavesTheSweep() {
        givenBack(permit);
        assertTrue(isLeft());

        declined.clearGivenBack(held.runId(), (binding, attempt) -> takenBack.add(attempt));
        declined.clearGivenBack(held.runId(), (binding, attempt) -> takenBack.add(attempt));

        assertFalse(isLeft());
        assertEquals(List.of(permit.permit().deliveryAttemptId()), takenBack);
        assertTrue(declined.isDeclined(permit));
        assertTrue(publications.claim(later(permit)));
    }

    /** Its publisher is on that arm. When the row forgot it, its next publisher would only read the old end again. */
    @Test
    void aBuildOfAnotherArmIsClearedByItsOwnWorkerOnly() throws SQLException {
        givenBack(permit);
        execute("UPDATE runworker.work_run SET held_by='KUBERNETES' WHERE run_id=?", held.runId());

        declined.clearGivenBack(held.runId(), (binding, attempt) -> takenBack.add(attempt));

        assertEquals(List.of(), takenBack);
        assertTrue(isLeft());
    }

    @Test
    void aBuildWhosePublisherStaysIsStillLeft() {
        givenBack(permit);

        assertThrows(IllegalStateException.class, () -> declined.clearGivenBack(held.runId(), (binding, attempt) -> {
            throw new IllegalStateException("TEST daemon refused");
        }));

        assertTrue(isLeft());
    }

    private boolean isLeft() {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT 1 FROM runworker.work_run WHERE run_id=? AND state='ready' AND permit_id IS NOT NULL")) {
            ps.setString(1, held.runId());
            try (ResultSet row = ps.executeQuery()) {
                return row.next();
            }
        } catch (SQLException unreadable) {
            throw new IllegalStateException(unreadable);
        }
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
            returned = threads.submit(() -> declined.giveBack(permit, null));
            until(() -> holder.waiting() == 1);
            assertEquals("publishing", rowOf(held).state());
        }

        assertTrue(returned.get(30, TimeUnit.SECONDS));
        assertEquals("ready", rowOf(held).state());
    }

    private Future<?> clearing() {
        return threads.submit(() -> declined.clearGivenBack(held.runId(), (binding, attempt) -> takenBack.add(attempt)));
    }

    /** The claim has the lock and moves the row on, so what was read before the wait is out of date. */
    @Test
    void aClaimThatWasFasterKeepsItsPublisher() throws Exception {
        givenBack(permit);
        Future<?> clearing;
        try (LockHolder claim = new LockHolder(held)) {
            clearing = clearing();
            until(() -> claim.waiting() == 1);
            execute("UPDATE runworker.work_run SET state='publishing' WHERE run_id=?", held.runId());
        }

        clearing.get(30, TimeUnit.SECONDS);
        assertEquals(List.of(), takenBack);
    }

    /** Then nobody knows whether the arm still has the old publisher, and the next permit must not be claimed. */
    @Test
    void aLockThatIsNotGivenIsAFailure() throws Exception {
        givenBack(permit);
        try (LockHolder other = new LockHolder(held)) {
            Future<?> clearing = clearing();
            until(() -> other.waiting() == 1);
            other.refuseWaiting();

            ExecutionException refused = assertThrows(ExecutionException.class, () -> clearing.get(30, TimeUnit.SECONDS));

            assertInstanceOf(IllegalStateException.class, refused.getCause());
        }
        assertEquals(List.of(), takenBack);
    }

    /** Nothing is left of a permit there, so a long check does not hold up the claim's own answer. */
    @Test
    void aBuildWithoutAnEarlierPermitWaitsForNoLock() throws Exception {
        try (LockHolder check = new LockHolder(held)) {
            clearing().get(10, TimeUnit.SECONDS);
            assertEquals(0, check.waiting());
        }
        assertEquals(List.of(), takenBack);
    }

    /** What a cluster says of a pod may quote the pod, and the pod has the link to the build. */
    @Test
    void theTextOfAnArmThatRefusesIsNotLogged() {
        fixture.runtime.publisher = mayStart -> SILENT;
        fixture.runtime.takesBack = attempt -> {
            throw new IllegalStateException("TEST http://test-store.example/TEST");
        };

        String logged = LoggedText.of(WorkRunWorker.class, () -> {
            fixture.builds.publish(permit);
            fixture.builds.publish(later(permit));
        });

        assertTrue(logged.contains("what its publication left was not removed"), logged);
        assertTrue(logged.contains("the publisher of its last permit was not removed"), logged);
        assertFalse(logged.contains("test-store.example"), logged);
    }

    /** The filter of the log cleans that line, and it knows only the secrets that are still held. */
    @Test
    void theReasonOfThePublisherIsLoggedWhileItsSecretsAreHeld() {
        String secrets = held.runId() + WorkRunWorker.PUBLICATION_SECRETS;
        fixture.runtime.publisher = mayStart -> {
            LiveSecrets.register(secrets, () -> SecretScrub.none());
            return SILENT;
        };
        List<Boolean> isHeld = new ArrayList<>();
        Logger log = Logger.getLogger(WorkRunWorker.class.getName());
        Filter before = log.getFilter();
        log.setFilter(entry -> {
            if (entry.getMessage().contains("nothing was pushed")) {
                isHeld.add(LiveSecrets.holds(secrets));
            }
            return true;
        });
        try {
            fixture.builds.publish(permit);
        } finally {
            log.setFilter(before);
        }

        assertEquals(List.of(true), isHeld);
        assertFalse(LiveSecrets.holds(secrets), "the next permit brings its own");
    }
}
