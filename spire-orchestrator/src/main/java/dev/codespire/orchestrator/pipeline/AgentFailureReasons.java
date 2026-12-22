package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.AgentReviewGenerated;
import dev.codespire.contract.review.FailedAgent;
import dev.codespire.orchestrator.review.restart.FailureOutlook;

import java.util.List;
import java.util.Set;

/**
 * The reasons a separate review agent did not finish, as the dashboard, the fan-out row and the posted summary show
 * them (review agents 2b, review of PR #502): a fixed, bounded set. Nothing else a worker sends is kept, so no exception
 * text, provider body or figure reaches a review; the detail stays in the worker's log.
 */
final class AgentFailureReasons {

    static final String CALL_FAILED = "the call failed";
    /** A retryable fault on the entry's last attempt: told apart from {@link #CALL_FAILED}, which the same call repeats. */
    static final String CALL_FAILED_TWICE = "the call failed twice";
    static final String EXPIRED = "expired before it started";
    static final String OUTCOME_UNKNOWN = "the call's outcome is unknown";
    static final String REFUSED_MODEL = "refused: the review's model may not be paid for now";
    static final String REFUSED_KEY = "refused: the review's provider has no API key that can pay now";
    static final String REFUSED_CAP = "refused: a spending cap was reached";
    static final String REFUSED_ACCOUNT = "refused: the repository's account is unavailable";

    private static final Set<String> KNOWN = Set.of(CALL_FAILED, CALL_FAILED_TWICE, REFUSED_MODEL, REFUSED_KEY,
            REFUSED_CAP, REFUSED_ACCOUNT, EXPIRED, "not in this review's plan", "its stored answer could not be read",
            OUTCOME_UNKNOWN, AgentResults.DEADLINE_FAILURE);

    /** The reasons that can go away by themselves; every other one needs a person or repeats. */
    private static final Set<String> CAN_GO_AWAY = Set.of(CALL_FAILED_TWICE, EXPIRED, OUTCOME_UNKNOWN,
            AgentResults.DEADLINE_FAILURE);

    private AgentFailureReasons() {
    }

    /** The reason as kept: a known one unchanged, anything else the plain category; null (an answer) stays null. */
    static String publicReason(String reason) {
        if (reason == null) {
            return null;
        }
        return KNOWN.contains(reason) ? reason : CALL_FAILED;
    }

    /** The reason an answer is kept with. A retryable one is kept only from the last attempt; before it, it is resent. */
    static String reasonOf(AgentReviewGenerated answer) {
        return answer.retryable() ? lastAttemptReason(answer.failure()) : publicReason(answer.failure());
    }

    /** The reason kept when a retryable fault ended an entry's last attempt: {@link #publicReason}, its repeat named. */
    static String lastAttemptReason(String reason) {
        String kept = publicReason(reason);
        return CALL_FAILED.equals(kept) ? CALL_FAILED_TWICE : kept;
    }

    /** Whether a call was made and failed; a key its vendor refuses looks the same, so it is worth a check. */
    static boolean anyCallFailed(List<FailedAgent> failed) {
        return failed.stream().map(FailedAgent::reason)
                .anyMatch(reason -> CALL_FAILED.equals(reason) || CALL_FAILED_TWICE.equals(reason));
    }

    static boolean anyRefusedForKey(List<FailedAgent> failed) {
        return failed.stream().map(FailedAgent::reason).anyMatch(REFUSED_KEY::equals);
    }

    /** A review that failed for its agents can go away only when each failed agent's reason can, and one is named. */
    static FailureOutlook outlook(List<FailedAgent> failed) {
        boolean goesAway = !failed.isEmpty() && failed.stream().map(FailedAgent::reason)
                .allMatch(reason -> reason != null && CAN_GO_AWAY.contains(reason));
        return goesAway ? FailureOutlook.CAN_GO_AWAY : FailureOutlook.STAYS;
    }

    /** {@code tests: no answer before the deadline; (combined call): the call failed: …}. */
    static String text(List<FailedAgent> failed) {
        if (failed.isEmpty()) {
            return "no agent answered";
        }
        return String.join("; ", failed.stream().map(f -> f.agent() + ": " + f.reason()).toList());
    }
}
