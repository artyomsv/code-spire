package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunReviewArtifact;
import dev.codespire.contract.review.ReviewRunBinding;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A reply run whose agent said its reply and wrote no answer file (seen live on 2026-12-14, a Claude Code FOLLOWUP):
 * the harness's final message of at least {@link ReadOnlyResults#MIN_FALLBACK_REPLY_CHARS} is the answer, scrubbed like
 * an artifact. A review or reconcile never falls back, and a written artifact always wins.
 */
class ReadOnlyResultsFinalMessageTest {

    private static final Map<String, Long> USAGE = Map.of("INPUT", 900L, "OUTPUT", 40L);

    /** Over the minimum, and quoting the model key so the scrub is seen. */
    private static final String SAID = "TEST-the anchored code already checks the bound; this finding stands. "
            + RunLauncherTest.MODEL_KEY;

    static RunCommand.ExecuteReviewRun ofKind(ReviewRunBinding.Kind kind) {
        RunCommand.ExecuteReviewRun base = ReviewRunDispatcherTest.REVIEW;
        ReviewRunBinding binding = base.review();
        return new RunCommand.ExecuteReviewRun(base.runId(), base.execution(), new ReviewRunBinding(binding.reviewId(),
                kind, binding.prId(), binding.commit(), binding.callSlot(), binding.round()), base.inputs());
    }

    private static ReadOnlyResults results(ReviewRunBinding.Kind kind) {
        return new ReadOnlyResults(RunLauncherTest.failuresWith(new Credentials() {
            @Override
            public Scm scm(String runId, String packed) {
                return new Scm(RunLauncherTest.SCM_USERNAME, RunLauncherTest.READ_SECRET,
                        RunLauncherTest.SCM_USERNAME, RunLauncherTest.WRITE_SECRET);
            }

            @Override
            public Map<String, String> harnessEnv(String runId, String packed) {
                return Map.of("OPENAI_API_KEY", RunLauncherTest.MODEL_KEY);
            }
        }), ofKind(kind));
    }

    private static RunResult finished() {
        return new RunResult.RunFinished(ReviewRunDispatcherTest.REVIEW.runId(), null, List.of(), List.of(), USAGE,
                false, List.of());
    }

    private static ReadOnlyResults.Left left(String finalMessage, String... publisherLines) {
        PublisherOutcome outcome = PublisherOutcome.withArtifactCap(256 * 1024);
        for (String line : publisherLines) {
            outcome.accept(line);
        }
        return new ReadOnlyResults.Left(outcome, Optional.ofNullable(finalMessage));
    }

    @Test
    void aReplyWithNoAnswerFileFallsBackToItsFinalMessageScrubbed() {
        RunReviewArtifact answer = assertInstanceOf(RunReviewArtifact.class,
                results(ReviewRunBinding.Kind.FOLLOWUP).of(finished(), left(SAID), 5));

        assertTrue(answer.text().startsWith("TEST-the anchored code already checks the bound"), answer.text());
        assertFalse(answer.text().contains(RunLauncherTest.MODEL_KEY), "the final message is scrubbed like a file");
        assertFalse(answer.overCap());
        assertEquals(USAGE, answer.tokenUsage());
    }

    /** An empty answer file is no answer either: the said reply is still delivered. */
    @Test
    void aReplyWithABlankAnswerFileFallsBackToItsFinalMessage() {
        RunReviewArtifact answer = assertInstanceOf(RunReviewArtifact.class,
                results(ReviewRunBinding.Kind.FOLLOWUP).of(finished(),
                        left(SAID, "{\"event\":\"artifact\",\"text\":\"  \"}"), 5));

        assertTrue(answer.text().startsWith("TEST-the anchored code"), answer.text());
    }

    /** "Reply written." is the agent's note about the file, never a reply: under the minimum it is still missing. */
    @Test
    void aShortFinalMessageIsNoReply() {
        String note = "x".repeat(ReadOnlyResults.MIN_FALLBACK_REPLY_CHARS - 1);

        RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class,
                results(ReviewRunBinding.Kind.FOLLOWUP).of(finished(), left("  " + note + "  "), 5));

        assertEquals(RunFailureCause.ARTIFACT_MISSING.name(), failed.cause());
        assertEquals(USAGE, failed.tokenUsage());
    }

    @Test
    void aFinalMessageAtTheMinimumIsAReply() {
        String reply = "x".repeat(ReadOnlyResults.MIN_FALLBACK_REPLY_CHARS);

        RunReviewArtifact answer = assertInstanceOf(RunReviewArtifact.class,
                results(ReviewRunBinding.Kind.FOLLOWUP).of(finished(), left(reply), 5));

        assertEquals(reply, answer.text());
    }

    /**
     * A final message that names the answer file says what happened to it ("I could not write $SPIRE_ARTIFACT: …"):
     * posting it as the reply would hide the failure, so it stays ARTIFACT_MISSING.
     */
    @Test
    void aFinalMessageNamingTheAnswerFileIsNoReply() {
        for (String mark : AnswerFileMentions.MARKS) {
            String note = "TEST-I could not write the reply to " + mark + ": permission denied, so here it is instead.";

            RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class,
                    results(ReviewRunBinding.Kind.FOLLOWUP).of(finished(), left(note), 5), mark);

            assertEquals(RunFailureCause.ARTIFACT_MISSING.name(), failed.cause(), mark);
        }
    }

    /** A review's and a reconcile's parsers decide a verdict from the answer file; a final message is never one. */
    @Test
    void aReviewOrReconcileNeverFallsBack() {
        for (ReviewRunBinding.Kind kind : List.of(ReviewRunBinding.Kind.REVIEW, ReviewRunBinding.Kind.RECONCILE)) {
            RunResult.RunFailed failed = assertInstanceOf(RunResult.RunFailed.class,
                    results(kind).of(finished(), left(SAID), 5), kind.name());

            assertEquals(RunFailureCause.ARTIFACT_MISSING.name(), failed.cause(), kind.name());
        }
    }

    @Test
    void aWrittenAnswerFileWinsOverTheFinalMessage() {
        RunReviewArtifact answer = assertInstanceOf(RunReviewArtifact.class,
                results(ReviewRunBinding.Kind.FOLLOWUP).of(finished(),
                        left(SAID, "{\"event\":\"artifact\",\"text\":\"TEST-the written reply\"}"), 5));

        assertEquals("TEST-the written reply", answer.text());
    }
}
