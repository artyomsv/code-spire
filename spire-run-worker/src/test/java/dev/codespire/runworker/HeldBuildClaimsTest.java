package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.RuntimeType;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** Who is let in to a held build's kept work: the claims of a check, of a build that continues, and of a permit. */
@QuarkusTest
class HeldBuildClaimsTest extends HeldBuildCase {

    @Test
    void aLateCheckIsRefusedWhileARetryRuns() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        runs.claim(fixture.retryOf(held));
        RunCommand.VerifyWork late = HeldBuildFixture.checkOf(held);

        fixture.check(late);

        assertEquals(COULD_NOT_RUN, fixture.reasonOf(late));
        assertEquals(List.of(), fixture.events);
        assertEquals(List.of(), fixture.runtime.removals, "a refused check does not call the runtime");
    }

    /** The retry's row says ready before the build it replaces is retired: in between, both rows are ready. */
    @Test
    void aLateCheckIsRefusedOnceTheRetryIsReadyAndARedeliveryStartsNothing() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(held);
        runs.claim(retry);
        fixture.becomesReady(retry);
        RunCommand.VerifyWork late = HeldBuildFixture.checkOf(held);

        fixture.check(late);
        fixture.check(late);

        assertEquals("ready", rowOf(held).state(), "the case this test is for");
        assertEquals(COULD_NOT_RUN, fixture.reasonOf(late));
        assertEquals(List.of(), fixture.events);
        assertEquals(HeldClaim.Answer.REDELIVERED, verifies.claim(late).answer());
    }

    /** Its worker may die right after the claim: the result is stored, and nobody waits for a check that made nothing. */
    @Test
    void aRefusedCheckIsOverInItsOwnClaim() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        runs.claim(fixture.retryOf(held));
        RunCommand.VerifyWork late = HeldBuildFixture.checkOf(held);

        assertEquals(HeldClaim.Answer.REFUSED, verifies.claim(late).answer());

        assertTrue(verifies.endable(RuntimeType.DOCKER, Set.of()).stream().noneMatch(row -> row.attemptId().equals(late.attemptId())));
        assertEquals(List.of(), owedChecks(held));
        fixture.checks.flush();
        assertEquals(COULD_NOT_RUN, fixture.reasonOf(late));
    }

    /** "No checks declared" would say that there was nothing to check; this one was not let in. */
    @Test
    void aRefusedCheckWithNoCommandsCouldNotRunEither() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        runs.claim(fixture.retryOf(held));
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        RunCommand.VerifyWork empty = new RunCommand.VerifyWork(check.runId(), check.work(), check.attemptId(),
                check.head(), List.of(), check.timeoutSeconds());

        fixture.check(empty);

        assertEquals(COULD_NOT_RUN, fixture.reasonOf(empty));
    }

    /** A retry that failed left the build it started from as it was, so that build may be checked again. */
    @Test
    void aBuildWhoseRetryFailedMayBeCheckedAgain() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(held);
        runs.claim(retry);
        runs.terminal(new RunResult.RunFailed(retry.runId(), "WORKER_FAILED", "TEST failed", false, null, List.of()));

        assertTrue(verifies.claim(HeldBuildFixture.checkOf(held)).isClaimed());
        assertTrue(runs.claim(fixture.retryOf(held)).isClaimed(), "and it may be retried again");
    }

    @Test
    void aCheckOfABuildThatIsPublishedOrRetiredCouldNotRun() {
        RunCommand.ExecuteWorkRun published = fixture.waiting();
        assertTrue(publications.claim(HeldBuildFixture.permitOf(published)));
        RunCommand.ExecuteWorkRun retired = fixture.waiting();
        assertTrue(runs.retire(retired.runId(), superseded(retired)));

        for (RunCommand.ExecuteWorkRun held : List.of(published, retired)) {
            RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
            fixture.check(check);
            assertEquals(COULD_NOT_RUN, fixture.reasonOf(check));
        }
        assertEquals(List.of(), fixture.events);
    }

    @Test
    void aCheckOfABuildThisDatabaseDoesNotKnowIsStillCheckpointMissing() {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.command());

        fixture.check(check);

        assertEquals("checkpoint_missing", fixture.reasonOf(check));
    }

    @Test
    void aRetryOfABuildThatIsBeingPublishedStartsNothing() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        assertTrue(publications.claim(HeldBuildFixture.permitOf(held)));
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(held);

        fixture.build(retry);
        fixture.build(retry);

        assertRefused(retry);
        assertEquals(1, fixture.reported.stream().filter(failureOf(retry)::equals).count(), "its result is sent once");
        assertEquals("publishing", rowOf(held).state());
    }

    /** It was pushed and its disk is about to go: a build let in now would lose the disk while it reads it. */
    @Test
    void aRetryOfABuildWhoseDiskWaitsToBeRemovedStartsNothing() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        assertTrue(publications.claim(HeldBuildFixture.permitOf(held)));
        runs.terminal(new RunResult.RunFinished(held.runId(), "refs/heads/spire/TEST-build", List.of("TEST-file"),
                List.of(), Map.of("INPUT", 7L), false, List.of()));
        assertEquals("finished", rowOf(held).state());
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(held);

        fixture.build(retry);

        assertRefused(retry);
        runs.released(held.runId());
        assertTrue(runs.claim(fixture.retryOf(held)).isClaimed(), "nothing is left to protect; it starts from the base");
    }

    @Test
    void aSecondRetryStartsNothingWhileTheFirstRunsOrWaits() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.ExecuteWorkRun first = fixture.retryOf(held);
        runs.claim(first);
        RunCommand.ExecuteWorkRun second = fixture.retryOf(held);
        fixture.build(second);
        assertRefused(second);

        fixture.becomesReady(first);
        RunCommand.ExecuteWorkRun third = fixture.retryOf(held);
        fixture.build(third);

        assertRefused(third);
        assertEquals("ready", rowOf(first).state());
        assertEquals("ready", rowOf(held).state());
    }

    private void assertRefused(RunCommand.ExecuteWorkRun build) {
        assertEquals("RUNTIME_UNAVAILABLE", failureOf(build).cause());
        assertEquals(HeldBuildUsers.IN_USE, failureOf(build).detail());
        assertEquals("finished", rowOf(build).state());
        assertEquals(HeldClaim.Answer.REDELIVERED, runs.claim(build).answer());
        assertEquals(List.of(), fixture.events, "no unit is created");
    }

    /** The build's claim names them, so a check whose own removal failed is not forgotten. */
    @Test
    void aBuildIsToldOfAFinishedCheckThatLeftSomethingBehind() {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = leavesSomethingBehind(held);

        HeldClaim claim = runs.claim(fixture.retryOf(held));

        assertTrue(claim.isClaimed());
        assertEquals(List.of(check.attemptId()), claim.checks());
    }

    /** All three claims wait for whoever holds the build, so the later one always reads the earlier one's row. */
    @Test
    void everyClaimOfOneBuildWaitsForTheSameLock() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(held);
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        Future<HeldClaim> checking;
        Future<HeldClaim> building;
        Future<HeldClaim> publishing;
        try (LockHolder holder = new LockHolder(held)) {
            checking = threads.submit(() -> verifies.claim(check));
            building = threads.submit(() -> runs.claim(retry));
            publishing = threads.submit(() -> publications.attempt(HeldBuildFixture.permitOf(held), WaitLimit.of(Duration.ofSeconds(30))));
            until(() -> holder.waiting() == 3);
            assertFalse(checking.isDone() || building.isDone() || publishing.isDone());
            assertTrue(runs.claim(fixture.retryOf(fixture.command())).isClaimed(), "a retry of another build waits for nobody");
        }
        boolean isPublished = publishing.get(30, TimeUnit.SECONDS).isClaimed();
        boolean isBuilt = building.get(30, TimeUnit.SECONDS).isClaimed();
        assertNotEquals(isPublished, isBuilt, "one of the two, and never both");
        assertFalse(isPublished && checking.get(30, TimeUnit.SECONDS).isClaimed(), "a check and a publication both started");
        assertEquals(HeldClaim.Answer.REFUSED, verifies.claim(HeldBuildFixture.checkOf(held)).answer());
    }
}
