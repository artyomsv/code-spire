package dev.codespire.runworker;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunReviewArtifact;
import dev.codespire.contract.event.RunWorkArtifact;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.harness.ReportedFailure;
import dev.codespire.runtime.ModelProxyReport;
import org.jboss.logging.Logger;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Turns what a read-only unit left behind into its one result (M4 slice 3, A1): the agent's artifact, scrubbed of
 * every credential the run was given, or {@code ARTIFACT_MISSING} with the usage the agent bought.
 *
 * <p>Scrubbed here, before it leaves the worker: the agent runs with the model key in its environment and can quote
 * it into the file, and the publisher's own redaction knows only the forge credential it was never given. Control
 * characters go first, so a key split by one cannot pass the scrub and be joined back by the orchestrator's own strip.
 * A failed agent keeps its own cause; this class sees only a run whose agent finished.
 *
 * <p>A harness review run's answer (harness reviews, step 4) takes the same path with a larger cap, and one difference:
 * an answer over its cap is a paid answer, so it comes back as a {@code RunReviewArtifact} marked over cap with the
 * usage it bought, never as {@code ARTIFACT_MISSING} and never as a lost run.
 */
final class ReadOnlyResults {

    private static final Logger LOG = Logger.getLogger(ReadOnlyResults.class);

    /** The shortest final message a reply run falls back to; below it the message is a note, not a reply. */
    static final int MIN_FALLBACK_REPLY_CHARS = 40;

    private final RunFailures failures;

    private final RunCommand.ExecuteWorkDraftRun draft;

    private final RunCommand.ExecuteReviewRun review;

    private final ModelProxyView proxy;

    /** What the unit's model proxy saw, and which paths are the harness's model calls; a run with no proxy sees none. */
    record ModelProxyView(ModelProxyReport report, Set<String> modelCallPaths) {
        static final ModelProxyView NONE = new ModelProxyView(ModelProxyReport.NONE, Set.of());
    }

    ReadOnlyResults(RunFailures failures, RunCommand.ExecuteWorkDraftRun draft) {
        this(failures, draft, ModelProxyView.NONE);
    }

    ReadOnlyResults(RunFailures failures, RunCommand.ExecuteWorkDraftRun draft, ModelProxyView proxy) {
        this.failures = failures;
        this.draft = draft;
        this.review = null;
        this.proxy = proxy;
    }

    /** A harness review run's answer (harness reviews, step 4). */
    ReadOnlyResults(RunFailures failures, RunCommand.ExecuteReviewRun review) {
        this(failures, review, ModelProxyView.NONE);
    }

    ReadOnlyResults(RunFailures failures, RunCommand.ExecuteReviewRun review, ModelProxyView proxy) {
        this.failures = failures;
        this.draft = null;
        this.review = review;
        this.proxy = proxy;
    }

    /**
     * What the unit left behind: the publisher's report, the harness's last final message, empty when it said none
     * ({@code HarnessAdapter.finalMessage}), and what it reported of a failure ({@code HarnessAdapter.reported}).
     */
    record Left(PublisherOutcome outcome, Optional<String> finalMessage, ReportedFailure reported) {
        Left(PublisherOutcome outcome) {
            this(outcome, Optional.empty());
        }

        Left(PublisherOutcome outcome, Optional<String> finalMessage) {
            this(outcome, finalMessage, ReportedFailure.NONE);
        }
    }

    RunResult of(RunResult interpreted, PublisherOutcome outcome, long activeWallSeconds) {
        return of(interpreted, new Left(outcome), activeWallSeconds);
    }

    RunResult of(RunResult interpreted, Left left, long activeWallSeconds) {
        if (!(interpreted instanceof RunResult.RunFinished finished)) {
            return interpreted;
        }
        PublisherOutcome outcome = left.outcome();
        Spent spent = new Spent(finished.tokenUsage(), activeWallSeconds);
        if (!finished.agentUnobserved() && review != null && outcome.artifactOverCap()) {
            return overCap(spent);
        }
        Optional<String> handed = handed(left);
        if (finished.agentUnobserved() || handed.isEmpty()) {
            return noAnswer(left, finished.tokenUsage());
        }
        String text = failures.scrubFor(execution()).clean(ControlCharacters.strip(handed.orElseThrow()));
        if (text.isBlank()) {
            return missing("the artifact was empty", outcome, finished.tokenUsage());
        }
        // Redaction replaces a secret with a marker that can be longer than it, so a text at the cap can grow past it.
        if (text.getBytes(StandardCharsets.UTF_8).length > maxTextBytes()) {
            return review != null ? overCap(spent)
                    : missing("the artifact is over its cap once credentials are redacted", outcome, finished.tokenUsage());
        }
        return answer(text, spent, outcome);
    }

    /**
     * The artifact, or for a reply run that wrote none, the harness's final message of at least
     * {@link #MIN_FALLBACK_REPLY_CHARS}: the agent said its reply and never wrote the file (seen live on 2026-12-14).
     * It then takes the artifact's path, scrub and cap included. A review or reconcile never falls back: its parsers
     * decide a verdict from the answer, and a final message is not one. A short message ("Reply written.") is the
     * agent's note about the file, never a reply; so is one that names the file ({@link AnswerFile#namedIn}). An agent
     * that wrote the file in a tool call brings no final message here at all ({@code RunEventFold.undeliveredMessage}).
     */
    private Optional<String> handed(Left left) {
        Optional<String> artifact = left.outcome().artifact();
        boolean written = artifact.filter(text -> !ControlCharacters.strip(text).isBlank()).isPresent();
        if (written || review == null || review.review().kind() != ReviewRunBinding.Kind.FOLLOWUP) {
            return artifact;
        }
        Optional<String> said = left.finalMessage()
                .filter(text -> ControlCharacters.strip(text).strip().length() >= MIN_FALLBACK_REPLY_CHARS)
                .filter(text -> !AnswerFile.namedIn(text));
        if (said.isEmpty()) {
            return artifact;
        }
        LOG.warnf("run %s: the reply was not written to its answer file; the answer is the agent's final message",
                review.runId());
        return said;
    }

    /** What the run bought and how long its agent was active, carried onto whichever result it ends as. */
    private record Spent(Map<String, Long> usage, long activeWallSeconds) {
    }

    private RunResult answer(String text, Spent spent, PublisherOutcome outcome) {
        if (review != null) {
            return new RunReviewArtifact(review.runId(), review.review(), text, false, spent.usage(),
                    spent.activeWallSeconds(), List.of());
        }
        return new RunWorkArtifact(draft.runId(), draft.draft(), text, outcome.repositoryChanged() > 0,
                spent.usage(), spent.activeWallSeconds(), List.of());
    }

    /** A review answer over its cap: no text, the usage it bought, and the mark that says why. */
    private RunReviewArtifact overCap(Spent spent) {
        return new RunReviewArtifact(review.runId(), review.review(), null, true, spent.usage(),
                spent.activeWallSeconds(), List.of());
    }

    private RunCommand.ExecuteRun execution() {
        return review != null ? review.execution() : draft.execution();
    }

    private int maxTextBytes() {
        return review != null ? RunReviewArtifact.MAX_TEXT_BYTES : RunWorkArtifact.MAX_TEXT_BYTES;
    }

    /**
     * A run that handed over no artifact. When its model proxy saw the vendor refuse the credential (401) or limit it
     * (429) on a model call, that is why there is no answer, even if the agent exited 0 (a limited Codex can), and the
     * pool must hear it: ARTIFACT_MISSING would leave the seat in use. A run that produced its answer after a 429
     * never reaches here and stays a success. What the harness reported goes with that refusal, which it explains; beside
     * ARTIFACT_MISSING it would explain nothing, since the agent went on and ended well after it.
     */
    private RunResult.RunFailed noAnswer(Left left, Map<String, Long> usage) {
        String why = "the run handed over no artifact";
        Optional<ModelProxyResults.Explained> explained = ModelProxyResults
                .explain(proxy.report(), proxy.modelCallPaths(), why)
                .filter(found -> found.cause() == RunFailureCause.CREDENTIAL_REJECTED
                        || found.cause() == RunFailureCause.CREDENTIAL_RATE_LIMITED);
        RunResult.RunFailed failed = explained.isEmpty() ? missing(why, left.outcome(), usage)
                : failures.of(execution(), explained.orElseThrow().cause().name(), explained.orElseThrow().detail())
                        .withUsage(usage);
        return failures.reported(execution(), failed, FailureReport.of(
                explained.isEmpty() ? ReportedFailure.NONE : left.reported(), proxy.report(), proxy.modelCallPaths()));
    }

    private RunResult.RunFailed missing(String why, PublisherOutcome outcome, Map<String, Long> usage) {
        List<String> refusals = outcome.handoffRefusals();
        String detail = refusals.isEmpty() ? why : why + "; refused: " + String.join(", ", refusals);
        return failures.of(execution(), RunFailureCause.ARTIFACT_MISSING.name(), detail).withUsage(usage);
    }
}
