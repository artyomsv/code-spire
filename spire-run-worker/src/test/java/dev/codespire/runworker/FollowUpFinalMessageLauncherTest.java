package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunReviewArtifact;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.harness.HarnessAdapter;
import dev.codespire.harness.claudecode.ClaudeCodeAdapter;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;

/**
 * The launcher's plumbing of the harness's final message (seen live on 2026-12-14): the agent's stdout through
 * {@link AgentLines} into the fold, and the fold's last final message into {@link ReadOnlyResults}, so a Claude Code
 * reply that said its answer and wrote no file is delivered rather than lost.
 */
class FollowUpFinalMessageLauncherTest {

    private static final String FIRST = "TEST-an earlier final message that a later one replaces in full.";

    private static final String LAST = "TEST-the reply the agent said in its last message and never wrote.";

    private final RunLauncherTest.FakeRuntime runtime = new RunLauncherTest.FakeRuntime();

    private final RunLauncher launcher = RunLauncherTest.launcher(runtime, new ClaudeCodeAdapter());

    @AfterEach
    void threads() {
        launcher.stopStreams();
    }

    private static String resultLine(String text) {
        return "{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,\"result\":\"" + text
                + "\",\"usage\":{\"input_tokens\":3,\"cache_creation_input_tokens\":0,"
                + "\"cache_read_input_tokens\":0,\"output_tokens\":1},\"session_id\":\"TEST-session\"}";
    }

    private RunResult launchReply() {
        launcher.builder = new RunUnitBuilder() {
            @Override
            BuiltUnit builtReview(RunCommand.ExecuteReviewRun review, HarnessAdapter harness) {
                return BuiltUnit.direct(null); // the real topology is RunUnitBuilderReviewTest's
            }
        };
        return launcher.launchReview(ReadOnlyResultsFinalMessageTest.ofKind(ReviewRunBinding.Kind.FOLLOWUP),
                RunObserver.IGNORING);
    }

    @Test
    void theLastFinalMessageReachesTheReplysAnswer() {
        runtime.agentLines = List.of(resultLine(FIRST), resultLine(LAST));

        RunReviewArtifact answer = assertInstanceOf(RunReviewArtifact.class, launchReply());

        assertEquals(LAST, answer.text());
        assertEquals(3L, answer.tokenUsage().get("INPUT"), "the reply still carries what it bought");
    }

    /** With no final message the reply is still ARTIFACT_MISSING, as before. */
    @Test
    void aReplyThatSaidNothingIsStillArtifactMissing() {
        runtime.agentLines = List.of("{\"type\":\"result\",\"subtype\":\"success\",\"is_error\":false,"
                + "\"usage\":{\"input_tokens\":3,\"output_tokens\":1},\"session_id\":\"TEST-session\"}");

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, launchReply());

        assertEquals("ARTIFACT_MISSING", failed.cause());
    }
}
