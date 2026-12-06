package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.review.FailedAgent;

import java.util.List;
import java.util.Set;

/**
 * The reasons a separate review agent did not finish, as the dashboard, the fan-out row and the posted summary show
 * them (review agents 2b, review of PR #502): a fixed, bounded set. Nothing else a worker sends is kept, so no exception
 * text, provider body or figure reaches a review; the detail stays in the worker's log.
 */
final class AgentFailureReasons {

    static final String CALL_FAILED = "the call failed";
    static final String REFUSED_MODEL = "refused: the review's model may not be paid for now";
    static final String REFUSED_CAP = "refused: a spending cap was reached";
    static final String REFUSED_ACCOUNT = "refused: the repository's account is unavailable";

    private static final Set<String> KNOWN = Set.of(CALL_FAILED, REFUSED_MODEL, REFUSED_CAP, REFUSED_ACCOUNT,
            "expired before it started", "not in this review's plan", "its stored answer could not be read",
            "the call's outcome is unknown",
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

    /** {@code tests: no answer before the deadline; (combined call): the call failed: …}. */
    static String text(List<FailedAgent> failed) {
        if (failed.isEmpty()) {
            return "no agent answered";
        }
        return String.join("; ", failed.stream().map(f -> f.agent() + ": " + f.reason()).toList());
    }
}
