package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunVerification;
import io.quarkus.test.junit.QuarkusTest;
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

        HeldClaim claim = publications.attempt(HeldBuildFixture.permitOf(held), LONG);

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
        assertEquals(HeldClaim.REFUSED, publications.attempt(HeldBuildFixture.permitOf(held), LONG));

        fixture.becomesReady(retry);

        assertEquals(HeldClaim.REFUSED, publications.attempt(HeldBuildFixture.permitOf(held), LONG));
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
                    HeldBuildFixture.permitOf(held, HeldBuildFixture.HEAD, expires), LONG));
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
                    () -> publications.attempt(HeldBuildFixture.permitOf(held), Duration.ofMillis(300)));

            assertEquals(HeldClaim.REFUSED, publishing.get(20, TimeUnit.SECONDS), "the lock is still held");
            assertEquals(0, holder.waiting());
        }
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
