package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.restart.FailureOutlook;
import dev.codespire.orchestrator.review.restart.ReviewRestarts;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.time.Duration;

/**
 * How a review's run that failed for good is settled, for {@link ResultSaga}: whether it restarts later in a new round
 * ({@link ReviewRestarts}, V139), the note its page shows, and the pipeline step it stalled on.
 */
@ApplicationScoped
class TerminalFailures {

    @Inject
    ReviewRestarts restarts;

    /** The quick retries the run used, of how many it had (ADR-016). */
    record Attempts(int used, int budget) {
        boolean spent() {
            return used >= budget;
        }
    }

    /**
     * Schedules the restart of a failure whose cause can go away, and returns the note. The caller ends the aggregate
     * after this, so a crash in between redelivers the failure and finds the scheduled restart.
     */
    String settle(ReviewFailed failed, FailureOutlook outlook, Attempts attempts) {
        boolean restarted = outlook != FailureOutlook.STAYS
                && restarts.schedule(failed.reviewId(), failed.commit(),
                        new ReviewRestarts.Policy(forgeWait(failed), outlook)).isPresent();
        return restarted ? "Failed at " + failed.phase() + "." : note(failed, attempts);
    }

    /** How long the next quick try waits: the policy's delay, or longer when the forge asked for it. */
    static Duration retryDelay(ReviewFailed failed, Duration policy) {
        Duration asked = forgeWait(failed);
        return asked.compareTo(policy) > 0 ? asked : policy;
    }

    /** What the forge that refused the review asked to wait; a restart before it would be refused again, and paid. */
    private static Duration forgeWait(ReviewFailed failed) {
        return failed.retryAfterSeconds() == null ? Duration.ZERO : Duration.ofSeconds(failed.retryAfterSeconds());
    }

    /**
     * The error as the log may hold it. A harness run's carries text the agent can shape, which may quote the reviewed
     * code, so the log points to the review page, whose copy only a signed-in viewer reads; the cause is logged with
     * the run's result.
     */
    static String loggable(ReviewFailed failed) {
        return ResultSaga.HARNESS_PHASE.equals(failed.phase()) ? "on the review page" : failed.error();
    }

    private static String note(ReviewFailed failed, Attempts attempts) {
        if (failed.retryable() && attempts.spent()) {
            return "Failed at " + failed.phase() + " after " + attempts.used() + " attempts (retry budget exhausted).";
        }
        if (failed.retryable()) {
            return "Failed at " + failed.phase() + " — provider unavailable, cannot retry.";
        }
        return "Failed terminally at " + failed.phase() + ".";
    }

    /** Map a worker failure phase to the pipeline step it stalled on. */
    static int stageOf(String phase) {
        String p = phase == null ? "" : phase.toLowerCase(java.util.Locale.ROOT);
        if (p.contains("diff")) {
            return ReviewProjection.STAGE_DIFF;
        }
        if (p.contains("context")) {
            return ReviewProjection.STAGE_CONTEXT;
        }
        if (p.contains("comment") || p.contains("post")) {
            return ReviewProjection.STAGE_COMMENTS;
        }
        return ReviewProjection.STAGE_REVIEW; // generate / llm / unknown
    }
}
