package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunFailureFacts;
import dev.codespire.contract.event.RunResult;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/** A result that replaces another keeps the facts of the failure, and says of a push only what somebody saw. */
class FailureFactsSurviveTest {

    private static final String RUN = RunDispatcherTest.EXECUTE.runId();

    private static final RunFailureFacts FACTS =
            new RunFailureFacts("TEST_code", "TEST message", "TEST-session", "TEST-req_1", true);

    private final DispatcherFixture fixture = new DispatcherFixture();

    @AfterEach
    void secrets() {
        LiveSecrets.forget(RUN);
    }

    private static RunResult.RunFailed failed(String runId) {
        return new RunResult.RunFailed(runId, "AGENT_FAILED", "TEST", true, null, List.of()).withFacts(FACTS);
    }

    private RunResult.RunFailed reported() {
        fixture.dispatcher.onCommand(new RunDispatcherTest.Delivery(fixture.order).of(RunDispatcherTest.EXECUTE))
                .toCompletableFuture().join();
        return assertInstanceOf(RunResult.RunFailed.class, fixture.results.sent.getLast());
    }

    @Test
    void aRunThatWasCancelledKeepsThem() {
        fixture.launcher.result = failed(RUN);
        fixture.launcher.onLaunch = () -> fixture.claims.taken.add(RUN + "/" + RunDispatcher.CANCEL_SLOT);

        RunResult.RunFailed cancelled = reported();

        assertEquals("CANCELLED", cancelled.cause());
        assertEquals(FACTS, cancelled.facts());
    }

    @Test
    void aHeldBuildThatWasCancelledKeepsThem() {
        RunResult.RunFailed cancelled = assertInstanceOf(RunResult.RunFailed.class, HeldCancellation.resultOf(
                fixture.dispatcher.failures, HeldRunLauncherTest.COMMAND, failed(HeldRunLauncherTest.COMMAND.runId())));

        assertEquals("CANCELLED", cancelled.cause());
        assertEquals(FACTS, cancelled.facts());
    }

    @Test
    void aResultTooLargeForTheBrokerSaysWhereTheBranchIs() {
        fixture.results.refuseFinished = true;

        RunResult.RunFailed compact = reported();

        assertEquals(true, compact.facts().pushed());
        assertTrue(compact.detail().contains("is at refs/heads/spire/finding-1"), compact.detail());
    }

    /** No ref can also be a publisher that said nothing, so the words and the fact both leave it open. */
    @Test
    void aResultTooLargeForTheBrokerWithNoRefLeavesThePushOpen() {
        fixture.results.refuseFinished = true;
        fixture.launcher.result = new RunResult.RunFinished(RUN, null, List.of("a.txt"), List.of(), null, false, List.of());

        RunResult.RunFailed compact = reported();

        assertNull(compact.facts().pushed());
        assertTrue(compact.detail().contains("it is not known whether anything was pushed"), compact.detail());
    }
}
