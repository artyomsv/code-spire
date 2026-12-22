package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import io.quarkus.test.junit.QuarkusTest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/** What two slots of one worker may do to each other's held builds and checks (artyomsv/code-spire#668). */
@QuarkusTest
class HeldBuildSlotsTest extends HeldBuildCase {

    private static final Duration SHORT = Duration.ofMillis(200);

    private static final String FAILED = "check_failed";

    /** The broker gives one record twice, to two slots. The refused delivery ends first. */
    @Test
    void aRepeatedCheckCommandDoesNotGiveTheCheckToRecovery() throws Exception {
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(fixture.waiting());
        fixture.runtime.exitCode = 1;
        Future<?> checking = startsChecking(check);

        fixture.check(check);
        fixture.checks.recover();

        assertTrue(fixture.runtime.live.containsKey(check.attemptId()), "recovery removed a check that works");
        assertNull(fixture.checked.get(check.attemptId()));
        fixture.runtime.live.get(check.attemptId()).countDown();
        checking.get(30, TimeUnit.SECONDS);
        assertEquals(FAILED, fixture.reasonOf(check));
    }

    /** The result lets a check of the build start, and that check registers the run that the build still forgets. */
    @Test
    void noOtherSlotSendsTheResultOfABuildThatStillCleansUp() {
        RunCommand.ExecuteWorkRun retry = fixture.retryOf(fixture.waiting());
        List<Boolean> sentEarly = new ArrayList<>();
        fixture.runtime.duringDestroy = () -> {
            fixture.builds.flushResults();
            sentEarly.add(isReported(retry));
        };

        fixture.build(retry);

        assertEquals(List.of(false), sentEarly);
        assertTrue(isReported(retry), "the build sends its own result when it has cleaned up");
    }

    private boolean isReported(RunCommand.ExecuteWorkRun build) {
        return fixture.reported.stream().anyMatch(result -> result.runId().equals(build.runId()));
    }

    /** It fails by itself while the removal still waits for the runtime, which on Kubernetes can take a minute. */
    @Test
    void aCheckThatFailsDuringItsRemovalKeepsItsOwnFailure() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        fixture.runtime.exitCode = 1;
        CountDownLatch removing = new CountDownLatch(1);
        CountDownLatch answers = new CountDownLatch(1);
        Future<?> checking = startsChecking(check);
        CountDownLatch ends = fixture.runtime.live.get(check.attemptId());
        fixture.runtime.duringRemoval = attempt -> {
            removing.countDown();
            HeldBuildFixture.await(answers);
        };
        Future<Boolean> ending = threads.submit(() -> users.endChecks(held.runId(), Duration.ofSeconds(30)));
        HeldBuildFixture.await(removing);

        fixture.runtime.duringRemoval = attempt -> { };
        ends.countDown();
        checking.get(30, TimeUnit.SECONDS);
        answers.countDown();

        assertEquals(FAILED, fixture.reasonOf(check));
        assertTrue(ending.get(30, TimeUnit.SECONDS));
    }

    /** The runtime refused every removal, so the check ended by itself and its code failed. */
    @Test
    void aCheckThatNobodyCouldRemoveKeepsItsOwnFailure() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        fixture.runtime.exitCode = 1;
        fixture.runtime.removalFails = true;
        Future<?> checking = startsChecking(check);
        assertFalse(users.endChecks(held.runId(), SHORT));

        fixture.runtime.live.get(check.attemptId()).countDown();

        checking.get(30, TimeUnit.SECONDS);
        assertEquals(FAILED, fixture.reasonOf(check));
    }

    /** The removals succeeded and found nothing, because the check had made nothing yet. */
    @Test
    void aCheckThatStartsAfterARemovalThatFoundNothingKeepsItsOwnFailure() throws Exception {
        RunCommand.ExecuteWorkRun held = fixture.waiting();
        RunCommand.VerifyWork check = HeldBuildFixture.checkOf(held);
        fixture.runtime.exitCode = 1;
        fixture.beforeTheFirstObject = new CountDownLatch(1);
        Future<?> checking = threads.submit(() -> fixture.check(check));
        HeldBuildFixture.await(fixture.checkClaimed);
        assertFalse(users.endChecks(held.runId(), SHORT));
        assertFalse(fixture.runtime.removals.isEmpty(), "the case this test is for");

        fixture.beforeTheFirstObject.countDown();
        until(() -> fixture.runtime.live.containsKey(check.attemptId()));
        fixture.runtime.live.get(check.attemptId()).countDown();

        checking.get(30, TimeUnit.SECONDS);
        assertEquals(FAILED, fixture.reasonOf(check));
    }
}
