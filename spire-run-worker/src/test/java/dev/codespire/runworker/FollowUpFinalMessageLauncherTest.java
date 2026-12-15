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

    /** A Claude Code tool call, as the stream-json line carries it: one {@code tool_use} block with its input. */
    private static String toolUseLine(String tool, String inputJson) {
        return "{\"type\":\"assistant\",\"message\":{\"role\":\"assistant\",\"content\":[{\"type\":\"tool_use\","
                + "\"id\":\"TEST-tool-1\",\"name\":\"" + tool + "\",\"input\":" + inputJson + "}]},"
                + "\"session_id\":\"TEST-session\"}";
    }

    /** An agent that only read files and said its reply: the observed failure, delivered from the final message. */
    @Test
    void aReplyThatOnlyReadFilesIsDeliveredFromItsFinalMessage() {
        runtime.agentLines = List.of(toolUseLine("Read", "{\"file_path\":\"/inputs/thread.md\"}"),
                toolUseLine("Bash", "{\"command\":\"git diff HEAD~1 HEAD\"}"), resultLine(LAST));

        RunReviewArtifact answer = assertInstanceOf(RunReviewArtifact.class, launchReply());

        assertEquals(LAST, answer.text());
    }

    /**
     * The measured lost reply (2026-12-15, Q6): the agent read the thread, printed the answer file's path, said its
     * reply and wrote nothing. Naming the file is not writing it, so the reply is delivered from the final message.
     */
    @Test
    void aReplyThatOnlyPrintedTheFilesPathIsDelivered() {
        runtime.agentLines = List.of(toolUseLine("Bash",
                "{\"command\":\"cat /inputs/thread.md; printenv SPIRE_ARTIFACT\"}"),
                toolUseLine("Bash", "{\"command\":\"echo $SPIRE_ARTIFACT\"}"), resultLine(LAST));

        RunReviewArtifact answer = assertInstanceOf(RunReviewArtifact.class, launchReply());

        assertEquals(LAST, answer.text());
    }

    /** A file-writing tool call on the answer file is an attempt: its final message is a note, never the reply. */
    @Test
    void aReplyThatWroteTheFileWithAToolIsStillArtifactMissing() {
        runtime.agentLines = List.of(toolUseLine("Write",
                "{\"file_path\":\"/scratch/artifact.md\",\"content\":\"TEST-reply\"}"), resultLine(LAST));

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, launchReply());

        assertEquals("ARTIFACT_MISSING", failed.cause());
    }

    /**
     * An agent that tried to write the answer file and failed ends with a note about the file; posting it would hide
     * the failure. A shell write into {@code $SPIRE_ARTIFACT} means it tried, so the reply stays ARTIFACT_MISSING.
     */
    @Test
    void aReplyThatTriedTheAnswerFileIsStillArtifactMissing() {
        runtime.agentLines = List.of(toolUseLine("Bash",
                "{\"command\":\"cat > \\\"$SPIRE_ARTIFACT\\\" <<'SPIRE_REPLY'\\nTEST-reply\\nSPIRE_REPLY\"}"),
                resultLine(LAST));

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class, launchReply());

        assertEquals("ARTIFACT_MISSING", failed.cause());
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
