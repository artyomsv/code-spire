package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunVerification;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Who counts as a user of a held build, so that a watchdog leaves it alone, and who does not. */
@QuarkusTest
class HeldStopsTest extends TwoWorkersCase {
    private RunCommand.ExecuteWorkRun held;

    @BeforeEach
    void aBuildThatWaits() {
        held = fixture.waiting();
    }

    /** What the watchdog is told, which must be what happened. */
    private boolean isStopped() {
        AtomicInteger stops = new AtomicInteger();
        boolean isStopped = other.watchdog.stops.whileUnused(held.runId(), Duration.ofDays(1), stops::incrementAndGet);
        assertEquals(isStopped ? 1 : 0, stops.get());
        return isStopped;
    }

    @Test
    void aBuildThatNobodyUsesIsStopped() {
        assertTrue(isStopped());
    }

    /** Its owner gave a sign of life a moment ago, and nothing of the check runs any more. */
    @Test
    void anEndedCheckIsNoUser() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        verifies.claim(check);
        assertFalse(isStopped(), "the case this test is for");

        assertTrue(verifies.finish(new RunVerification.RunWorkVerified(check.runId(), check.work(), VerifyOutcomes.refused(check))));

        assertTrue(isStopped());
    }

    @Test
    void aCheckOfAnotherBuildIsNoUser() {
        verifies.claim(HeldBuildFixture.checkOf(fixture.waiting()));

        assertTrue(isStopped());
    }

    @Test
    void aPreservedLeaseIsNoUser() {
        assertTrue(leases.take(held.runId()));
        assertFalse(isStopped(), "the case this test is for");

        leases.preserve(held.runId());

        assertTrue(isStopped());
    }

    @Test
    void aLeaseOfADeadWorkerIsNoUser() {
        assertTrue(leases.take(held.runId()));

        change("UPDATE runworker.run_lease SET heartbeat_at=now()-interval '2 days' WHERE run_id=?", held.runId());

        assertTrue(isStopped());
    }

    /** One build whose lock is taken must not hold up the sweep of all the others. */
    @Test
    void aTakenLockEndsTheWait() throws Exception {
        try (LockHolder holder = new LockHolder(held)) {
            Future<Boolean> stopping = threads.submit(this::isStopped);

            assertFalse(stopping.get(20, TimeUnit.SECONDS));
            assertEquals(0, holder.waiting());
        }
    }

    /** Only a taken lock is an answer. Any other fault must be seen. */
    @Test
    void aFaultOfTheDatabaseIsNoTakenLock() {
        assertThrows(SQLException.class, () -> BuildTransaction.underTheLock(dataSource, held.runId(), c -> {
            throw new SQLException("TEST refused", "42000");
        }));
    }
}
