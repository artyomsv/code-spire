package dev.codespire.orchestrator.review.restart;

import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.event.ReviewFailurePhase;
import dev.codespire.contract.event.RunFailureCause;
import dev.codespire.orchestrator.policy.RunFailurePolicy;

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
    PROMPT_SAFETY_REFUSED,
    STAYS;

    /**
     * The failures that left no review on the forge. {@code post-comments} may have left one, so it never restarts. A
     * refused review ({@code post-refused}) left none, only answers in older threads.
     */
    private static final Set<String> NO_REVIEW_POSTED =
            Set.of("fetch-diff", "generate", "harness-prepare", ReviewFailurePhase.POST_REFUSED);

    /** A worker's failure: a transient fault that left no review, the reviewer's credential not refused. */
    public static FailureOutlook of(ReviewFailed failure) {
        return failure.retryable() && !failure.credentialRejected() && NO_REVIEW_POSTED.contains(failure.phase())
                ? CAN_GO_AWAY : STAYS;
    }

    /** A harness review run's failure, by the cause on the wire. */
    public static FailureOutlook ofRunCause(String cause) {
        RunFailurePolicy.Outcome outcome = RunFailurePolicy.classify(cause);
        if (outcome.cause() == RunFailureCause.PROMPT_SAFETY_REFUSED) return PROMPT_SAFETY_REFUSED;
        return outcome.transientFailure() ? CAN_GO_AWAY : STAYS;
    }
}
