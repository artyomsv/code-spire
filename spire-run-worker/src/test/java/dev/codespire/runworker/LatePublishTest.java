package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.event.RunFailureFacts;
import dev.codespire.contract.event.RunResult;
import dev.codespire.harness.FailureCause;
import dev.codespire.harness.ReportedFailure;
import dev.codespire.harness.RunEventSummary;
import dev.codespire.harness.TerminalOutcome;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.ModelProxyReport;
import dev.codespire.runtime.PublishEnd;
import dev.codespire.runtime.RunHandle;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/** A pushing run on an arm that runs the publisher after the agent. */
class LatePublishTest {

    private static final String PUSHED =
            "{\"event\":\"pushed\",\"ref\":\"refs/heads/spire/TEST\",\"changed\":[]}";

    private static final String REFUSED =
            "{\"event\":\"gate_refused\",\"blocked\":[{\"path\":\"TEST\",\"kind\":\"ADDED\"}],\"changed\":[]}";

    private static final String NOTHING = "{\"event\":\"nothing_to_publish\"}";

    private final LateArm arm = new LateArm();

    private final Observer observer = new Observer();

    /** Prints its lines when asked to publish, and records every call in {@code lifecycle}. */
    private static final class LateArm extends HeldRunLauncherTest.HeldRuntime {
        List<String> late = List.of(PUSHED);
        PublishEnd end = PublishEnd.ended();
        RuntimeException publishFails;
        ModelProxyReport report = ModelProxyReport.NONE;

        @Override
        public ModelProxyReport modelProxyOf(RunHandle handle) {
            return report;
        }

        @Override
        public Duration publishWindow() {
            return Duration.ofSeconds(1);
        }

        @Override
        public PublishEnd publish(RunHandle handle, Map<String, String> store, Consumer<String> lines) {
            lifecycle.add("publish");
            assertEquals(Map.of(), store, "a run that pushes keeps no build");
            late.forEach(lines);
            if (publishFails != null) {
                throw publishFails;
            }
            return end;
        }

        /** This arm can do it for a held build, so only the kind of the run keeps it from being asked. */
        @Override
        public PublishEnd gateAgain(RunHandle handle, Consumer<String> lines) {
            throw new AssertionError("a publisher that pushes may have pushed, so there is no second one");
        }

        @Override
        public void attach(RunHandle handle, LogChannel channel, Consumer<String> lines) {
            if (channel == LogChannel.PUBLISHER) {
                throw new AssertionError("this arm has no publisher beside the agent");
            }
        }
    }

    private final class Observer extends NoOpRunObserver {
        boolean stopped;

        @Override
        public void agentEnded() {
            arm.lifecycle.add("agentEnded");
        }

        @Override
        public Map<String, String> storeEnvironment(StoreReport seen) {
            throw new AssertionError("only a held build goes to a store");
        }

        @Override
        public boolean mayPublish() {
            return !stopped;
        }
    }

    private RunResult launch() {
        return RunLauncherTest.launcher(arm, new RunLauncherTest.FakeAdapter()).launch(RunLauncherTest.COMMAND, observer);
    }

    /** The answer is taken before the publisher starts, so a stopping worker cannot replace a push by its own report. */
    @Test
    void theWorkIsPublishedAfterTheAnswerIsTakenAndBeforeTheUnitIsDestroyed() {
        RunResult.RunFinished finished = assertInstanceOf(RunResult.RunFinished.class, launch());

        assertEquals("refs/heads/spire/TEST", finished.pushedRef());
        assertEquals(List.of("salvage", "agentEnded", "publish", "destroy"), arm.lifecycle);
        assertEquals(List.of("salvage", "agentEnded"), arm.egressReadAfter,
                "a publication may take minutes, and the proxies' logs may go meanwhile");
    }

    /** The agent is gone, so there is nothing to stop; a cancel here would delete the records of the run. */
    @Test
    void aRefusalIsReportedAndStopsNothing() {
        arm.late = List.of(REFUSED);

        RunResult.RunFinished finished = assertInstanceOf(RunResult.RunFinished.class, launch());

        assertTrue(finished.refused());
        assertEquals(List.of("salvage", "agentEnded", "publish", "destroy"), arm.lifecycle);
    }

    @Test
    void aRunThatChangedNothingIsFinishedWithNoRef() {
        arm.late = List.of(NOTHING);

        assertNull(assertInstanceOf(RunResult.RunFinished.class, launch()).pushedRef());
    }

    @Test
    void aPublisherThatEndedWithoutAReportIsUnknownAndNotRetried() {
        arm.late = List.of();

        assertUnknown(launch());
    }

    @Test
    void anUnreadablePublisherIsUnknownAndNotRetried() {
        arm.late = List.of();
        arm.end = PublishEnd.unread("TEST-log lost");

        RunResult.RunFailed failed = assertUnknown(launch());

        assertTrue(failed.detail().contains("TEST-log lost"), failed.detail());
    }

    @Test
    void aPublishThatThrowsIsUnknownAndNotRetried() {
        arm.late = List.of();
        arm.publishFails = new IllegalStateException("TEST-api away");

        assertUnknown(launch());
    }

    /** The agent failed and its publisher's end is unknown: the result is replaced, and why the agent failed stays. */
    @Test
    void anUnreadablePublisherKeepsWhatTheAgentReported() {
        arm.late = List.of();
        arm.end = PublishEnd.unread("TEST-log lost");
        arm.finalization = Finalization.salvaged(1, "TEST exit");
        String modelCall = "/TEST/model";
        arm.report = new ModelProxyReport(1, Map.of(), List.of(), Map.of(), null,
                List.of(new ModelProxyReport.RequestId(modelCall, "TEST-req_1")));
        ReportedFailure reported = new ReportedFailure("TEST_code", "TEST message", "TEST-session");
        RunLauncher launcher = RunLauncherTest.launcher(arm, new RunLauncherTest.FakeAdapter() {
            @Override
            public TerminalOutcome classify(int exitCode, RunEventSummary seen) {
                return TerminalOutcome.failure(FailureCause.PROVIDER_ERROR, "TEST", reported);
            }
        });
        LauncherBuilderFakes.building(launcher, RunLauncherModelProxyTest.directUnit(), Set.of(modelCall));

        RunResult.RunFailed failed = assertUnknown(launcher.launch(RunLauncherTest.COMMAND, observer));

        assertEquals(new RunFailureFacts("TEST_code", "TEST message", "TEST-session", "TEST-req_1", null), failed.facts());
    }

    @Test
    void aReportedPushStandsWhateverHappenedToTheLogAfterIt() {
        arm.end = PublishEnd.unread("TEST-log broke after the push");

        assertEquals("refs/heads/spire/TEST", assertInstanceOf(RunResult.RunFinished.class, launch()).pushedRef());
    }

    @Test
    void aPublisherThatNeverStartedSaysThatNothingWasPushed() {
        arm.late = List.of();
        arm.end = PublishEnd.notStarted("TEST-unschedulable");

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, launch());

        assertEquals("SALVAGE_FAILED", failed.cause());
        assertTrue(failed.detail().contains("was not pushed"), failed.detail());
        assertEquals(false, failed.facts().pushed());
        assertTrue(failed.detail().contains("TEST-unschedulable"), failed.detail());
    }

    /** Nothing was pushed, so the lost sandbox is the whole story, and that cause may be retried. */
    @Test
    void aLostSandboxKeepsItsCauseWhenNothingCouldBePublished() {
        arm.late = List.of();
        arm.finalization = Finalization.vanished("TEST-node drained");
        arm.end = PublishEnd.notStarted("TEST-disk away");

        assertEquals("SANDBOX_LOST", assertInstanceOf(RunResult.RunFailed.class, launch()).cause());
    }

    @Test
    void aPushOutranksALostSandbox() {
        arm.finalization = Finalization.vanished("TEST-node drained");

        assertEquals("refs/heads/spire/TEST", assertInstanceOf(RunResult.RunFinished.class, launch()).pushedRef());
    }

    @Test
    void aStoppedRunIsNotPublished() {
        observer.stopped = true;

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, launch());

        assertEquals(List.of("salvage", "agentEnded", "destroy"), arm.lifecycle);
        assertTrue(failed.detail().contains(LatePublish.STOPPED), failed.detail());
    }

    private static RunResult.RunFailed assertUnknown(RunResult result) {
        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, result);
        assertEquals("SALVAGE_FAILED", failed.cause());
        assertTrue(failed.detail().contains("not known"), failed.detail());
        assertNull(failed.facts().pushed(), "a person who reads that nothing was pushed starts it again");
        assertEquals(false, failed.retryable());
        return failed;
    }
}
