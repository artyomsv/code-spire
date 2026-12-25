package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/** What the removal of a guest may cost the others, and when a host that is silent is not lost. */
@QuarkusTest
class TwoHostsGuestGuardsTest extends TwoHostsCase {

    private void removeGuestsOfB() {
        new GuestUnits(b.worker.builds, b.arm).remove();
    }

    /** A daemon that says nothing would keep the lock, and every other host waits for it. */
    @Test
    void theDaemonIsAskedOnceBeforeTheLock() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        leftOnB(build);
        List<String> asked = new ArrayList<>();
        b.arm.beforeTheHold = () -> asked.add("question, lock free: " + isLockFree(build.runId()));
        b.arm.duringDestroy = () -> asked.add("removal, lock free: " + isLockFree(build.runId()));

        removeGuestsOfB();

        assertEquals(List.of("question, lock free: true", "removal, lock free: false"), asked);
    }

    private boolean isLockFree(String runId) {
        try {
            return BuildTransaction.underTheLock(dataSource, runId, c -> true);
        } catch (SQLException failure) {
            throw new IllegalStateException(failure);
        }
    }

    @Test
    void aPassWhoseTimeIsOverRemovesNothing() throws SQLException {
        leftOnB(stored());
        b.worker.builds.stored.passLimit = Duration.ZERO;

        removeGuestsOfB();

        assertEquals(0, removalsOn(b));
    }

    @Test
    void aPassEndsAtTheFirstRefusal() throws SQLException {
        leftOnB(stored());
        leftOnB(stored());
        b.arm.duringDestroy = () -> {
            throw new IllegalStateException("TEST daemon refused");
        };

        removeGuestsOfB();

        assertEquals(1, removalsOn(b));
    }

    /** One of an older worker, which may be on this host. */
    @Test
    void aRunningCheckThatNamesNoHostKeepsTheGuest() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        leftOnB(build);
        b.stores.verifies.claim(HeldBuildFixture.checkOf(build));
        execute("UPDATE runworker.work_verify SET ran_on=NULL,owner_seen_at=now()-interval '13 days' WHERE run_id=?",
                build.runId());

        removeGuestsOfB();

        assertEquals(0, removalsOn(b));
    }

    /** The database was away for long, so every host looks silent. The one that has the publisher gets time to come back. */
    @Test
    void aWorkerThatJustCameBackCallsNoOtherHostLost() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        b.stores.publications.claim(permitOf(build));
        execute("UPDATE runworker.work_run SET updated_at=now()-interval '3 hours' WHERE run_id=?", build.runId());
        execute("UPDATE runworker.run_lease SET heartbeat_at=now()-interval '3 hours' WHERE run_id=?", build.runId());
        HeartbeatLiveness back = HeartbeatLivenessTest.started();
        back.written();
        back.clock = HeartbeatLivenessTest.at(Duration.ofSeconds(59)); // One stale time is a minute here.
        fixture.builds.liveness = back;

        fixture.builds.recover();
        assertEquals("publishing", rowOf(build).state());

        back.clock = HeartbeatLivenessTest.at(Duration.ofSeconds(60));
        fixture.builds.recover();
        assertInstanceOf(RunResult.RunFailed.class, rowOf(build).terminal());
    }
}
