package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.runtime.RunHandle;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** What a host makes for a stored build of another host, or of its own after the drop, and who removes it. */
@QuarkusTest
class TwoHostsGuestTest extends TwoHostsCase {

    private static final Duration LONG = Duration.ofSeconds(30);

    /** Host B checked the build, and its own removal failed. */
    private RunCommand.VerifyWork leftOnB(RunCommand.ExecuteWorkRun build) {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(build);
        b.arm.passes.add(check.attemptId());
        b.arm.removalFails = true;
        b.worker.check(check);
        assertTrue(b.worker.checked.containsKey(check.attemptId()), "host B can check it");
        return check;
    }

    private String check(String column, UUID attempt) throws SQLException {
        return texts("SELECT " + column + "::text FROM runworker.work_verify WHERE attempt_id=CAST(? AS uuid)",
                attempt.toString()).getFirst();
    }

    @Test
    void anotherHostChecksAStoredBuildAndRemovesItsOwnContainers() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();

        RunCommand.VerifyWork check = leftOnB(build);
        assertEquals(HOST_B, check("ran_on", check.attemptId()));
        assertEquals(List.of(HOST_B), hostsOfGuests(build.runId()));

        b.worker.builds.recover();
        assertEquals(1, removalsOn(b));
        assertEquals(List.of(), hostsOfGuests(build.runId()));
        assertEquals(0, removalsOn(a), "the build stays on its host");
    }

    /** Each of the four next users asks for the checks that are in its way. */
    @Test
    void aFinishedCheckOfAnotherHostDoesNotHoldBackTheNextUser() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        leftOnB(build);

        RunCommand.ExecuteWorkRun retry = fixture.retryOf(build);
        assertEquals(HeldClaim.claimed(List.of()), runs.claim(retry));
        runs.terminal(superseded(retry));
        assertTrue(a.disks.drop(build.runId(), () -> true));
        assertEquals(HeldClaim.claimed(List.of()), publications.attempt(permitOf(build), WaitLimit.of(LONG)));
        assertTrue(users.endChecks(build.runId(), LONG));
        assertEquals(List.of(), fixture.runtime.removals, "host A cannot see it, so it is not asked to remove it");

        RunCommand.ExecuteWorkRun next = stored();
        leftOnB(next);
        assertEquals(HeldClaim.claimed(List.of()), verifies.claim(HeldBuildFixture.checkOf(next)));
    }

    @Test
    void aHostNeverRecordsTheCheckOfAnotherHostAsRemoved() throws SQLException {
        RunCommand.VerifyWork check = leftOnB(stored());

        users.cleaned(check.attemptId());
        assertNull(check("cleaned_at", check.attemptId()));

        b.worker.builds.users.cleaned(check.attemptId());
        assertNotNull(check("cleaned_at", check.attemptId()));
    }

    @Test
    void aHostEndsOnlyItsOwnSilentChecks() throws SQLException {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(stored());
        assertTrue(b.stores.verifies.claim(check).isClaimed());
        execute("UPDATE runworker.work_verify SET owner_seen_at=now()-interval '13 days' WHERE run_id=?", check.runId());

        for (String lane : List.of("on", "off")) {
            fixture.checks.buildLane = BuildLaneTest.lane(lane);
            fixture.checks.recover();
            assertEquals("running", check("state", check.attemptId()), "with the build lane " + lane);
        }
        assertEquals(List.of(), fixture.runtime.removals);

        HostWorker nextOnB = hostOn(b.arm, "TEST-host-b");
        nextOnB.worker.checks.recover();
        assertEquals("finished", check("state", check.attemptId()));
        assertEquals(List.of(check.attemptId()), b.arm.removals);
    }

    @Test
    void aGuestIsNotRemovedWhileItsCheckRuns() throws SQLException {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(stored());
        assertTrue(b.stores.verifies.claim(check).isClaimed());

        b.worker.builds.recover();
        assertEquals(0, removalsOn(b));
        assertEquals(List.of(HOST_B), hostsOfGuests(check.runId()));

        b.worker.checks.recover(); // No thread of it runs the check, so it ends it.
        b.worker.builds.recover();
        assertEquals(1, removalsOn(b));
    }

    /** The list can be a minute old when a guest is removed, and a check may have begun since. */
    @Test
    void aGuestWhoseCheckBeganAfterTheListIsNotRemoved() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        leftOnB(build);
        GuestRows guestsOfB = b.worker.builds.guests;
        GuestRows.Guest listed = guestsOfB.removable().stream().filter(guest -> guest.runId().equals(build.runId()))
                .findFirst().orElseThrow();
        assertTrue(b.stores.verifies.claim(HeldBuildFixture.checkOf(build)).isClaimed());

        assertFalse(guestsOfB.remove(listed, guest -> fail("a check of this host uses the build")));
    }

    /** A thread here can still be at work when its rows say that it is over. */
    @Test
    void aGuestIsNotRemovedWhileAThreadHereHasTheRun() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        leftOnB(build);
        b.worker.builds.registry.register(build.runId(), "TEST-harness", new RunHandle(build.runId(), build.runId()),
                RunNotes.IGNORING);

        b.worker.builds.recover();

        assertEquals(0, removalsOn(b));
    }

    @Test
    void aGuestStaysWhileSomebodyHasTheLockOfItsBuild() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        leftOnB(build);

        try (LockHolder claim = new LockHolder(build)) {
            b.worker.builds.recover();
            assertEquals(0, removalsOn(b));
        }

        b.worker.builds.recover();
        assertEquals(1, removalsOn(b));
    }

    @Test
    void aRefusalOfTheDaemonKeepsTheRow() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        leftOnB(build);
        b.arm.duringDestroy = () -> {
            throw new IllegalStateException("TEST daemon refused");
        };

        b.worker.builds.recover();

        assertEquals(List.of(HOST_B), hostsOfGuests(build.runId()));
    }

    @Test
    void aStoppingWorkerRemovesNoGuest() throws SQLException {
        leftOnB(stored());
        b.worker.builds.registry.stop();

        new GuestUnits(b.worker.builds, b.arm).remove();

        assertEquals(0, removalsOn(b));
    }

    /** A removal takes everything of the run, and the disk of the build is the first copy of it. */
    @Test
    void theGuestRowOfTheBuildingHostNeverRemovesABuildThatIsStillOnItsDisk() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(build);
        fixture.runtime.passes.add(check.attemptId());
        fixture.check(check);
        assertEquals(List.of(HOST_A), hostsOfGuests(build.runId()), "its own host may use it again after the drop");

        fixture.builds.recover();
        assertEquals(0, removalsOn(a));

        execute("UPDATE runworker.work_run SET handoff_dropped_at=now() WHERE run_id=?", build.runId());
        fixture.builds.recover();
        assertEquals(1, removalsOn(a));
        assertEquals(List.of(), hostsOfGuests(build.runId()));
    }

    @Test
    void aBuildThatNoStoreHasGetsNoGuestRow() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();

        assertTrue(verifies.claim(HeldBuildFixture.checkOf(build)).isClaimed());

        assertEquals(List.of(), hostsOfGuests(build.runId()));
    }

    @Test
    void aDroppedBuildThatItsOwnHostCheckedIsStillRemovedThereAfterAnotherHostReleasedIt() throws SQLException {
        RunCommand.ExecuteWorkRun build = fixture.waiting();
        isDropped(build.runId());
        leavesSomethingBehind(build);
        runs.terminal(superseded(build));
        endedLongAgo(build.runId());

        b.retention.sweep();
        assertNotNull(text("released_at", build.runId()));
        assertEquals(0, removalsOn(a));

        fixture.builds.recover();
        assertEquals(1, removalsOn(a));
        assertEquals(List.of(), hostsOfGuests(build.runId()));
    }

    /** The guest has the hold label, and that alone keeps it: the watchdog knows nothing of the rows here. */
    @Test
    void theWatchdogKeepsAGuest() throws SQLException {
        RunCommand.ExecuteWorkRun build = stored();
        leftOnB(build);
        b.arm.ids.add(build.runId());
        b.arm.isHeld = true;

        watchdogOf(b).sweep();

        assertEquals(List.of(), b.arm.destroyed);
        assertEquals(List.of(HOST_B), hostsOfGuests(build.runId()));
    }

    private OrphanWatchdog watchdogOf(HostWorker host) {
        OrphanWatchdog watchdog = new OrphanWatchdog();
        watchdog.runtime = host.arm;
        watchdog.leases = host.stores.leases;
        watchdog.claims = host.stores.claims;
        watchdog.registry = host.worker.builds.registry;
        watchdog.results = host.worker.builds.results;
        watchdog.enabled = true;
        watchdog.staleAfterSeconds = TwoWorkersCase.STALE_AFTER_SECONDS;
        watchdog.heartbeatEvery = Duration.ofSeconds(30);
        watchdog.stops = new HeldStops();
        watchdog.stops.dataSource = dataSource;
        return watchdog;
    }

    /** Two workers of one host, on Docker and in one run namespace: each ends and removes what the other one left. */
    @Test
    void aSiblingOnOneHostEndsAndRemovesWhatTheOtherOneLeft() throws SQLException {
        for (boolean isUnitKept : new boolean[] {false, true}) {
            fixture.runtime.isUnitKept = isUnitKept;
            HostWorker sibling = hostOn(fixture.runtime, TestHosts.APPLICATION);
            RunCommand.ExecuteWorkRun build = stored();
            RunCommand.VerifyWork check = HeldBuildFixture.checkOf(build);
            assertTrue(a.stores.verifies.claim(check).isClaimed());
            execute("UPDATE runworker.work_verify SET owner_seen_at=now()-interval '2 days' WHERE run_id=?", build.runId());

            assertEquals(HeldClaim.busy(List.of(check.attemptId())),
                    sibling.stores.publications.attempt(permitOf(build), WaitLimit.of(LONG)));
            sibling.worker.checks.recover();

            assertEquals("finished", check("state", check.attemptId()));
            assertNotNull(check("cleaned_at", check.attemptId()));
            assertTrue(sibling.stores.publications.claim(permitOf(build)));
        }
    }

    /** In a namespace the anchor of the unit names everything of the run, and no other host reads its builds. */
    @Test
    void aHostThatKeepsItsUnitsHasNoGuests() throws SQLException {
        fixture.runtime.isUnitKept = true;
        RunCommand.ExecuteWorkRun build = stored();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(build);
        fixture.runtime.passes.add(check.attemptId());
        a.worker.check(check);
        assertTrue(a.stores.publications.claim(permitOf(build)));

        assertEquals(List.of(), hostsOfGuests(build.runId()));
        assertFalse(a.worker.builds.guests.removable().stream().anyMatch(guest -> guest.runId().equals(build.runId())));
    }
}
