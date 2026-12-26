package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunVerification;
import io.quarkus.test.junit.QuarkusTest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** A permit and the checks of the build it publishes: a good one ends them, and any other touches nothing. */
@QuarkusTest
class HeldBuildPublicationTest extends HeldBuildCase {
    private static final Duration LONG = Duration.ofSeconds(30);

    @Test
    void aPermitEndsTheCheckBeforeItPublishes() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        Future<?> checking = startsChecking(HeldBuildFixture.checkOf(held));

        fixture.builds.publish(HeldBuildFixture.permitOf(held));

        checking.get(30, TimeUnit.SECONDS);
        assertEquals(List.of("check started", "check removed", "published with 0 checks", "destroyed with 0 checks"),
                fixture.events);
    }

    @Test
    void aPermitNamesTheChecksThatAreTheOnlyThingInItsWay() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        verifies.claim(check);

        HeldClaim claim = publications.attempt(HeldBuildFixture.permitOf(held), WaitLimit.of(LONG));

        assertEquals(HeldClaim.busy(List.of(check.attemptId())), claim);
        assertEquals("ready", rowOf(held).state());
        assertEquals(List.of(), fixture.runtime.removals, "an attempt only looks");
    }

    private void publishesNothingAndEndsNoCheck(RunCommand.ExecuteWorkRun held, RunCommand.PublishWorkRun permit) {
        fixture.builds.publish(permit);

        assertEquals(List.of(), fixture.runtime.removals, "a permit that publishes nothing ended a check");
        assertEquals(List.of(), fixture.events);
        assertEquals("ready", rowOf(held).state());
    }

    @Test
    void anExpiredPermitEndsNoCheck() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        verifies.claim(HeldBuildFixture.checkOf(held));

        publishesNothingAndEndsNoCheck(held,
                HeldBuildFixture.permitOf(held, HeldBuildFixture.HEAD, Instant.now().minusSeconds(1)));
    }

    @Test
    void aPermitForAnotherHeadEndsNoCheck() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        verifies.claim(HeldBuildFixture.checkOf(held));

        publishesNothingAndEndsNoCheck(held,
                HeldBuildFixture.permitOf(held, "c".repeat(40), Instant.now().plusSeconds(60)));
    }

    @Test
    void aPermitForARevokedBuildEndsNoCheck() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        verifies.claim(HeldBuildFixture.checkOf(held));
        runs.revoke(new RunCommand.HoldWorkRun(held.runId(), held.work()));

        publishesNothingAndEndsNoCheck(held, HeldBuildFixture.permitOf(held));
    }

    @Test
    void aPermitForACancelledBuildEndsNoCheck() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        verifies.claim(HeldBuildFixture.checkOf(held));
        claims.claim(held.runId(), RunDispatcher.CANCEL_SLOT);

        publishesNothingAndEndsNoCheck(held, HeldBuildFixture.permitOf(held));
    }

    @Test
    void aPermitIsRefusedWhileAnotherBuildStartsFromTheSameWork() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(held);
        runs.claim(retry);
        assertEquals(HeldClaim.REFUSED, publications.attempt(HeldBuildFixture.permitOf(held), WaitLimit.of(LONG)));

        fixture.becomesReady(retry);

        assertEquals(HeldClaim.REFUSED, publications.attempt(HeldBuildFixture.permitOf(held), WaitLimit.of(LONG)));
        publishesNothingAndEndsNoCheck(held, HeldBuildFixture.permitOf(held));
    }

    /** The build still waits while the first check is ended, so a second one can be let in meanwhile. */
    @Test
    void aCheckThatStartsWhileThePermitWaitsIsEndedToo() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork first = HeldBuildFixture.checkOf(held);
        RunCommand.VerifyWork second = HeldBuildFixture.checkOf(held);
        Future<?> checking = startsChecking(first);
        fixture.runtime.duringRemoval = attempt -> verifies.claim(second);
        Future<?> publishing = threads.submit(() -> fixture.builds.publish(HeldBuildFixture.permitOf(held)));
        until(() -> fixture.runtime.removals.contains(second.attemptId()));
        assertFalse(fixture.events.contains("published with 0 checks"), "the second check is not over");

        verifies.finish(new RunVerification.RunWorkVerified(second.runId(), second.work(), VerifyOutcomes.refused(second)));

        publishing.get(30, TimeUnit.SECONDS);
        checking.get(30, TimeUnit.SECONDS);
        assertTrue(fixture.events.contains("published with 0 checks"), fixture.events.toString());
    }

    /** The database's {@code now()} is the start of the transaction: a permit judged by it could publish after its end. */
    @Test
    void aPermitThatExpiresWhileItWaitsForTheLockIsRefused() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        Instant expires = Instant.now().plusSeconds(3);
        Future<HeldClaim> publishing;
        try (LockHolder holder = new LockHolder(held)) {
            publishing = threads.submit(() -> publications.attempt(
                    HeldBuildFixture.permitOf(held, HeldBuildFixture.HEAD, expires), WaitLimit.of(LONG)));
            until(() -> holder.waiting() == 1);
            assertTrue(Instant.now().isBefore(expires), "it began while the permit was good");
            until(() -> Instant.now().isAfter(expires.plusMillis(200)));
        }

        assertEquals(HeldClaim.REFUSED, publishing.get(30, TimeUnit.SECONDS));
        assertEquals("ready", rowOf(held).state());
    }

    @Test
    void aPermitDoesNotWaitForTheLockForLongerThanItMay() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        try (LockHolder holder = new LockHolder(held)) {
            Future<HeldClaim> publishing = threads.submit(
                    () -> publications.attempt(HeldBuildFixture.permitOf(held), WaitLimit.of(Duration.ofMillis(300))));

            assertEquals(HeldClaim.REFUSED, publishing.get(20, TimeUnit.SECONDS), "the lock is still held");
            assertEquals(0, holder.waiting());
        }
    }

    /** The database counts the wait for each lock from zero, so two locks could take twice the time. */
    @Test
    void theTimeOfAPermitCoversBothOfItsLocks() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        try (Connection row = dataSource.getConnection()) {
            row.setAutoCommit(false);
            lockTheRowOf(held, row);
            long start = System.nanoTime();
            Future<HeldClaim> publishing;
            try (LockHolder holder = new LockHolder(held)) {
                publishing = threads.submit(() -> publications.attempt(
                        HeldBuildFixture.permitOf(held), WaitLimit.of(Duration.ofSeconds(4))));
                until(() -> holder.waiting() == 1);
                until(() -> System.nanoTime() - start > TimeUnit.SECONDS.toNanos(3));
            }

            assertEquals(HeldClaim.REFUSED, publishing.get(30, TimeUnit.SECONDS));
            assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(6), "the second lock got a time of its own");
            row.rollback();
        }
    }

    /** The lease is written last, while the claim holds the build's lock and its row. */
    @Test
    void theTimeOfAPermitCoversTheLeaseToo() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        leases.take(held.runId());
        try (Connection row = dataSource.getConnection(); Connection lease = dataSource.getConnection()) {
            row.setAutoCommit(false);
            lease.setAutoCommit(false);
            lockTheRowOf(held, row);
            lock("SELECT 1 FROM runworker.run_lease WHERE run_id=? FOR UPDATE", held, lease);
            long start = System.nanoTime();
            Future<HeldClaim> publishing = threads.submit(() -> publications.attempt(
                    HeldBuildFixture.permitOf(held), WaitLimit.of(Duration.ofSeconds(4))));
            until(() -> System.nanoTime() - start > TimeUnit.SECONDS.toNanos(3));
            row.rollback();

            assertEquals(HeldClaim.REFUSED, publishing.get(30, TimeUnit.SECONDS));
            assertTrue(System.nanoTime() - start < TimeUnit.SECONDS.toNanos(6), "the lease got a time of its own");
            lease.rollback();
        }
        assertEquals("ready", rowOf(held).state());
    }

    private static void lockTheRowOf(RunCommand.ExecuteWorkRun held, Connection c) throws SQLException {
        lock("SELECT 1 FROM runworker.work_run WHERE run_id=? FOR UPDATE", held, c);
    }

    private static void lock(String query, RunCommand.ExecuteWorkRun held, Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(query)) {
            ps.setString(1, held.runId());
            ps.executeQuery().close();
        }
    }

    @Test
    void aClaimWhoseTimeIsOverPublishesNothing() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();

        assertEquals(HeldClaim.REFUSED,
                publications.attempt(HeldBuildFixture.permitOf(held), WaitLimit.of(Duration.ZERO)));
        assertEquals("ready", rowOf(held).state());
    }

    /** Between the first question and the update a query runs, and the permit can end in that time. */
    @Test
    void aPermitThatEndsAfterItWasJudgedIsRefusedByTheUpdate() {
        RunCommand.ExecuteWorkRun expired = fixture.waiting();
        RunCommand.ExecuteWorkRun cancelled = fixture.waiting();
        RunCommand.ExecuteWorkRun revoked = fixture.waiting();
        claims.claim(cancelled.runId(), RunDispatcher.CANCEL_SLOT);
        runs.revoke(new RunCommand.HoldWorkRun(revoked.runId(), revoked.work()));

        isRefusedByTheUpdate(expired, Instant.now().minusSeconds(1));
        isRefusedByTheUpdate(cancelled, Instant.now().plusSeconds(60));
        isRefusedByTheUpdate(revoked, Instant.now().plusSeconds(60));
    }

    private void isRefusedByTheUpdate(RunCommand.ExecuteWorkRun held, Instant expires) {
        WorkPublicationClaims judgedBefore = new WorkPublicationClaims() {
            @Override boolean isAllowedNow(Connection c, RunCommand.PublishWorkRun request) {
                return true;
            }
        };
        judgedBefore.dataSource = dataSource;
        judgedBefore.store = runs;
        judgedBefore.leases = leases;
        judgedBefore.host = publications.host;
        RunCommand.PublishWorkRun permit = HeldBuildFixture.permitOf(held, HeldBuildFixture.HEAD, expires);

        assertEquals(HeldClaim.REFUSED, judgedBefore.attempt(permit, WaitLimit.of(LONG)));
        assertEquals("ready", rowOf(held).state());
    }

    @Test
    void aPermitWaitsForACheckThatStaysOnlyUntilItExpires() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        startsChecking(HeldBuildFixture.checkOf(held));
        fixture.runtime.removalFails = true;
        RunCommand.PublishWorkRun permit =
                HeldBuildFixture.permitOf(held, HeldBuildFixture.HEAD, Instant.now().plusSeconds(2));

        threads.submit(() -> fixture.builds.publish(permit)).get(30, TimeUnit.SECONDS);

        assertFalse(permit.permit().validAt(Instant.now().plusMillis(500)), "it tried for as long as the permit was good");
        assertEquals(List.of("check started"), fixture.events);
        assertEquals("ready", rowOf(held).state());
    }
}
