package dev.codespire.orchestrator.review.restart;

import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.event.ReviewFailurePhase;
import dev.codespire.contract.event.RunFailureCause;

import java.util.EnumSet;
import java.util.Set;

/**
 * Whether a review's terminal failure can go away by itself, so an automatic restart is worth its cost (spec §5). An
 * allowlist: a phase or a cause added later does not restart until someone puts it here.
 *
 * <p>Not {@link RunFailureCause#isRetryable}: that answer serves builds, where a missing artifact means the same prompt
 * ends the same way. Here a person would click Re-run, and the maximum bounds the cost.
 */
public enum FailureOutlook {

    CAN_GO_AWAY,
    STAYS;

    /**
     * The failures that left no review on the forge. {@code post-comments} may have left one, so it never restarts. A
     * refused review ({@code post-refused}) left none, only answers in older threads.
     */
    private static final Set<String> NO_REVIEW_POSTED =
            Set.of("fetch-diff", "generate", "harness-prepare", ReviewFailurePhase.POST_REFUSED);

    private static final Set<RunFailureCause> RUN_CAUSES = EnumSet.of(RunFailureCause.MODEL_UNAVAILABLE,
            RunFailureCause.ARTIFACT_MISSING, RunFailureCause.SALVAGE_FAILED, RunFailureCause.SANDBOX_LOST,
            RunFailureCause.RUNTIME_UNAVAILABLE, RunFailureCause.IMAGE_UNAVAILABLE, RunFailureCause.CLONE_FAILED,
            RunFailureCause.WORKER_FAILED);

    /** An alias of {@code SANDBOX_LOST} that repeats: a large change runs out of memory again, after a paid run. */
    private static final String OUT_OF_MEMORY = "OUT_OF_MEMORY";

    /** A worker's failure: a transient fault that left no review, the reviewer's credential not refused. */
    public static FailureOutlook of(ReviewFailed failure) {
        return failure.retryable() && !failure.credentialRejected() && NO_REVIEW_POSTED.contains(failure.phase())
                ? CAN_GO_AWAY : STAYS;
    }

    /** A harness review run's failure, by the cause on the wire. */
    public static FailureOutlook ofRunCause(String cause) {
        boolean outOfMemory = cause != null && OUT_OF_MEMORY.equalsIgnoreCase(cause.strip());
        return !outOfMemory && RUN_CAUSES.contains(RunFailureCause.of(cause)) ? CAN_GO_AWAY : STAYS;
    }
}
