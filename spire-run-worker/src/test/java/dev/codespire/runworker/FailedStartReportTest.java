package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.RunHandle;
import jakarta.enterprise.inject.Vetoed;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * A run whose unit never started, and whose leftovers the watchdog then finds with no lease. The second result was
 * SANDBOX_LOST, a cause that may have spent, so a run that never ran got a charge.
 */
class FailedStartReportTest {

    private static final RunCommand.ExecuteReviewRun REVIEW = ReviewRunDispatcherTest.REVIEW;

    private final List<String> order = new ArrayList<>();

    private final RunDispatcherTest.FakeClaims claims = new RunDispatcherTest.FakeClaims(order);

    private final RunDispatcherTest.FakeEmitter results = new RunDispatcherTest.FakeEmitter();

    private final WatchdogFixture.ListingRuntime runtime = new WatchdogFixture.ListingRuntime();

    private final WatchdogFixture watchdog = new WatchdogFixture(runtime, claims);

    /** The launch of a unit whose image is missing: a result, and no unit announced. */
    @Vetoed
    private static final class NeverStarts extends RunLauncher {
        @Override
        public RunResult launchReview(RunCommand.ExecuteReviewRun review, RunObserver observer) {
            return new RunResult.RunFailed(review.runId(), RunFailureCause.IMAGE_UNAVAILABLE.name(), "TEST-no-image",
                    true, null, List.of());
        }
    }

    @BeforeEach
    void leftovers() {
        runtime.units.add(new RunHandle(REVIEW.runId(), "TEST-leftover-anchor"));
        runtime.finalization = Finalization.vanished("TEST-no-pod");
    }

    private void runFailsToStart() {
        ReviewRunDispatcher dispatcher = new ReviewRunDispatcher();
        dispatcher.hand = new WorkInHand();
        dispatcher.owed = DispatcherFixture.owedTo(dispatcher.hand, results);
        dispatcher.claims = claims;
        dispatcher.runtime = runtime;
        dispatcher.launcher = new NeverStarts();
        dispatcher.results = results;
        dispatcher.leases = new RunDispatcherTest.FakeLeases(order);
        dispatcher.registry = new RunRegistry();
        dispatcher.failures = RunLauncherTest.failuresWith(null);
        dispatcher.resultAckSeconds = 1;
        dispatcher.onCommand(new RunDispatcherTest.Delivery(order).of(REVIEW)).toCompletableFuture().join();
    }

    private static List<String> causesOf(List<RunResult> results) {
        return results.stream().map(result -> ((RunResult.RunFailed) result).cause()).toList();
    }

    @Test
    void aRunThatFailedToStartIsNotReportedAgainByTheWatchdog() {
        runFailsToStart();

        watchdog.sweep();

        assertEquals(List.of(RunFailureCause.IMAGE_UNAVAILABLE.name()), causesOf(results.sent));
        assertEquals(List.of(), watchdog.reported, "one run, two results");
        assertEquals(List.of(), runtime.units, "the leftovers are still removed");
    }

    @Test
    void aResultTheBrokerRefusedIsStillReportedByTheWatchdog() {
        results.refuseAll = true;
        runFailsToStart();

        watchdog.sweep();

        assertEquals(List.of(RunFailureCause.SANDBOX_LOST.name()), causesOf(watchdog.reported));
    }
}
