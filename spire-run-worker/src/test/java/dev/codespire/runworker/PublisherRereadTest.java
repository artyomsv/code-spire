package dev.codespire.runworker;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunReviewArtifact;
import dev.codespire.contract.event.RunWorkArtifact;
import dev.codespire.harness.HarnessAdapter;
import dev.codespire.harness.TokenBucket;
import dev.codespire.harness.UsageReport;
import dev.codespire.runtime.Finalization;
import dev.codespire.runtime.LogChannel;
import dev.codespire.runtime.RunHandle;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

/**
 * A live follow that ended before the publisher's answer reached it: the launcher reads the publisher's log once
 * more, before the unit is destroyed, and the answer it finds there is the run's (artyomsv/code-spire#555).
 */
class PublisherRereadTest {

    private static final String ANSWER_LINE = "{\"event\":\"artifact\",\"text\":\"TEST-findings\"}";

    private static final String REFUSAL_LINE =
            "{\"event\":\"handoff_file_refused\",\"file\":\"artifact.md\",\"why\":\"SYMLINK\"}";

    private static final String PLAIN_LINE = "TEST-plain text line";

    private static final String READ_AGAIN = "readLog";

    private static final String MISSING = "ARTIFACT_MISSING";

    /** An arm whose second read brings {@link #log}, or fails with {@link #readFails}. */
    private static final class RereadRuntime extends RunLauncherTest.FakeRuntime {

        Optional<String> log = Optional.empty();

        RuntimeException readFails;

        final List<LogChannel> channels = new ArrayList<>();

        @Override
        public Optional<String> readLog(RunHandle handle, LogChannel channel) {
            lifecycle.add(READ_AGAIN);
            channels.add(channel);
            if (readFails != null) {
                throw readFails;
            }
            return log;
        }
    }

    private final RereadRuntime runtime = new RereadRuntime();

    private final RunLauncher launcher = launcher();

    private RunLauncher launcher() {
        RunLauncherTest.FakeAdapter adapter = new RunLauncherTest.FakeAdapter();
        adapter.usage = UsageReport.of(Map.of(TokenBucket.INPUT, 7L));
        RunLauncher built = RunLauncherTest.launcher(runtime, adapter);
        built.builder = new RunUnitBuilder() {
            @Override
            BuiltUnit builtRun(RunCommand.ExecuteRun command, HarnessAdapter harness) {
                return BuiltUnit.direct(null);
            }

            @Override
            BuiltUnit builtReview(RunCommand.ExecuteReviewRun review, HarnessAdapter harness) {
                return BuiltUnit.direct(null);
            }

            @Override
            BuiltUnit builtReadOnly(RunCommand.ExecuteWorkDraftRun draft, HarnessAdapter harness) {
                return BuiltUnit.direct(null);
            }
        };
        return built;
    }

    @AfterEach
    void threads() {
        launcher.stopStreams();
    }

    private static RunObserver observer() {
        return new RecordingRunObserver(new ArrayList<>());
    }

    private RunResult review() {
        return launcher.launchReview(ReviewRunDispatcherTest.REVIEW, observer());
    }

    @Test
    void anAnswerTheLiveFollowMissedIsReadAgainBeforeTheUnitGoes() {
        runtime.log = Optional.of(PLAIN_LINE + "\n" + ANSWER_LINE + "\n");

        RunReviewArtifact answer = assertInstanceOf(RunReviewArtifact.class, review());

        assertEquals("TEST-findings", answer.text());
        assertEquals(List.of(LogChannel.PUBLISHER), runtime.channels);
        assertTrue(runtime.lifecycle.indexOf(READ_AGAIN) < runtime.lifecycle.indexOf("destroy"),
                runtime.lifecycle.toString());
    }

    @Test
    void aSpecificationRunIsReadAgainToo() {
        runtime.log = Optional.of(ANSWER_LINE);

        assertInstanceOf(RunWorkArtifact.class, launcher.launchReadOnly(ReadOnlyRunLauncherTest.DRAFT, observer()));
    }

    /** What the live follow saw stands: the refusal it read is still named. */
    @Test
    void aSecondReadWithNoAnswerKeepsTheLiveOutcome() {
        runtime.publisherLines = List.of(REFUSAL_LINE);
        runtime.log = Optional.of(PLAIN_LINE);

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, review());

        assertEquals(MISSING, failed.cause());
        assertTrue(failed.detail().contains("artifact.md:SYMLINK"), failed.detail());
    }

    @Test
    void anArmThatCannotReadAgainLeavesTheRunWithoutAnAnswer() {
        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, review());

        assertEquals(MISSING, failed.cause());
    }

    @Test
    void aFailedSecondReadLeavesTheLiveOutcome() {
        runtime.readFails = new IllegalStateException("TEST-api-server-away");

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, review());

        assertEquals(MISSING, failed.cause());
    }

    @Test
    void anAnswerTheLiveFollowHadIsNotReadAgain() {
        runtime.publisherLines = List.of(ANSWER_LINE);

        assertInstanceOf(RunReviewArtifact.class, review());
        assertEquals(List.of(), runtime.channels, "a second read of every finished unit costs a call per run");
    }

    @Test
    void aBuildRunIsNotReadAgain() {
        runtime.log = Optional.of(ANSWER_LINE);

        launcher.launch(RunLauncherTest.COMMAND, observer());

        assertEquals(List.of(), runtime.channels, "a build hands over no answer to look for");
    }

    // ---- a unit the cluster took away: the answer in hand decides ----

    private static final String LOST = "SANDBOX_LOST";

    private void lost() {
        runtime.finalization = Finalization.vanished("TEST-the cluster took the unit pod away (Evicted)");
    }

    @Test
    void aLostUnitWhoseAnswerWasReadLiveDeliversIt() {
        lost();
        runtime.publisherLines = List.of(ANSWER_LINE);

        assertEquals("TEST-findings", assertInstanceOf(RunReviewArtifact.class, review()).text());
    }

    @Test
    void aLostUnitWhoseAnswerOnlyTheSecondReadFoundDeliversIt() {
        lost();
        runtime.log = Optional.of(ANSWER_LINE);

        assertEquals("TEST-findings", assertInstanceOf(RunReviewArtifact.class, review()).text());
    }

    @Test
    void aLostUnitWithNoAnswerIsALostSandbox() {
        lost();
        runtime.log = Optional.of(PLAIN_LINE);

        assertEquals(LOST, assertInstanceOf(RunResult.RunFailed.class, review()).cause());
    }

    /** Only a unit whose result is its answer: a build's sandbox lost is lost whatever its publisher printed. */
    @Test
    void aLostBuildIsALostSandbox() {
        lost();
        runtime.publisherLines = List.of(ANSWER_LINE);

        assertEquals(LOST, assertInstanceOf(RunResult.RunFailed.class,
                launcher.launch(RunLauncherTest.COMMAND, observer())).cause());
    }

    /** A pod nobody can read any more: the agent's exit is unknown, so the answer in hand decides. */
    @Test
    void aGoneUnitWhoseAnswerWasReadDeliversIt() {
        runtime.finalization = Finalization.vanished("TEST-no unit pod of the run remains");
        runtime.publisherLines = List.of(ANSWER_LINE);

        assertInstanceOf(RunReviewArtifact.class, review());
    }

    /** The arm saw the agent fail on its own (UnitOutcome): its printed answer is a failed run's, never delivered. */
    @Test
    void anAgentThatFailedOnItsOwnIsAFailureWhateverItPrinted() {
        runtime.finalization = Finalization.salvaged(1, "TEST-agent exited 1");
        runtime.publisherLines = List.of(ANSWER_LINE);

        assertInstanceOf(RunResult.RunFailed.class, review());
    }
}
