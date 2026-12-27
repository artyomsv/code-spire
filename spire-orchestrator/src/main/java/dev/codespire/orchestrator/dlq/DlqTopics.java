package dev.codespire.orchestrator.dlq;

import java.util.Set;

/**
 * Maps a dead-lettered record's {@code type} discriminator to the cs.* topic it was
 * originally published on, so replay re-publishes to the right place. Deterministic and
 * unit-testable — deliberately NOT derived from SmallRye's own DLQ headers (CONTRACT §9).
 */
final class DlqTopics {

    static final String COMMANDS = "cs.commands";
    static final String RESULTS = "cs.results";
    static final String INTEGRATION = "cs.integration";

    /** The review worker's agent lane (review agents, increment 2): one separate agent's call, unordered. */
    static final String AGENT_REVIEWS = "cs.agent-reviews";

    private static final Set<String> ACTION_COMMAND_TYPES = Set.of(
            "FetchDiff", "GatherContext", "GenerateReview", "VerifyFindings", "PostComments", "AnswerFollowUp",
            "PrepareHarnessReview", "FinishHarnessReview", "PrepareHarnessReply", "PostHarnessReply", "MergeFindings");

    private static final Set<String> RESULT_EVENT_TYPES = Set.of(
            "DiffFetched", "ContextAssembled", "ReviewGenerated", "FindingsVerified", "CommentsPosted",
            "ReviewFailed", "FollowUpGenerated", "FollowUpPosted", "HarnessReviewPrepared", "HarnessReviewGenerated",
            "HarnessReviewFailed", "HarnessReplyPrepared", "AgentsPlanned", "AgentReviewGenerated", "FindingsMerged");

    private static final Set<String> INGRESS_EVENT_TYPES = Set.of(
            "PullRequestEventReceived", "PullRequestClosed", "ManualCommandReceived",
            "AuthorReplied", "PushReceived");

    /**
     * The factory's topics. Before these sets existed a run record fell through to
     * {@code cs.commands}, where the review worker's deserializer cannot read it: the run was never
     * recovered, and a record carrying credentials was copied onto a second topic.
     */
    static final String RUN_COMMANDS = "cs.run-commands";
    static final String RUN_RESULTS = "cs.run-results";

    /**
     * Control, which rides its own topic because a run holds the work channel for its whole time.
     *
     * <p>A replayed control record has to land where a listener is actually reading. {@code CancelRun}
     * moved here from {@link #RUN_COMMANDS} when control moved topics: replaying it onto the work
     * topic now reaches only the dispatcher, which no longer acts on it, so the cancel would be
     * recovered onto a channel that drops it — the same silent loss this class was written to stop,
     * one topic along. {@code SteerRun} was in no set at all and fell through to {@code cs.commands}.
     */
    static final String RUN_CONTROL = "cs.run-control";

    private static final Set<String> RUN_COMMAND_TYPES = Set.of("ExecuteRun", "VerifyWork");

    /** The run-worker's review lane (harness reviews, step 4): a review run never replays onto the build lane. */
    static final String REVIEW_RUNS = "cs.review-runs";

    /** What a verify unit found (M4): its own topic, never cs.run-results, where the item bridge reads results. */
    static final String RUN_VERIFICATIONS = "cs.run-verifications";

    private static final Set<String> RUN_CONTROL_TYPES = Set.of("CancelRun", "SteerRun");

    private static final Set<String> RUN_RESULT_TYPES = Set.of("RunStarted", "RunFinished", "RunFailed", "RunReviewArtifact",
<<<<<<< HEAD
            "RunCredentialObserved", "RunPublicationClaimed", "RunPublicationParked",
            "RunWorkStoreUnavailable");
=======
            "RunCredentialObserved", "RunWorkStoreUnavailable", "RunWorkHeldElsewhere");
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e

    /**
     * The harness side channels (M3.5 parts F and M). Without these a dead-lettered model-list or
     * sign-in record was replayed onto {@code cs.commands}, where nothing reads it (review of PR #168).
     */
    static final String HARNESS_IMAGE_COMMANDS = "cs.harness-image-commands";
    static final String HARNESS_IMAGE_RESULTS = "cs.harness-image-results";
    static final String HARNESS_SIGN_IN_COMMANDS = "cs.harness-sign-in-commands";
    static final String HARNESS_SIGN_IN_RESULTS = "cs.harness-sign-in-results";

    private static final Set<String> HARNESS_SIGN_IN_COMMAND_TYPES = Set.of("Start", "Cancel");

    private static final Set<String> HARNESS_SIGN_IN_RESULT_TYPES = Set.of("Prompted", "Completed", "Failed");

    private DlqTopics() {
    }

    /** Unknown/blank types fall back to cs.commands — the biggest DLQ source is AnswerFollowUp. */
    static String forType(String type) {
        if ("RepositoryDelivery".equals(type)) return "cs.repository-integration";
        if ("RepositoryRegistration".equals(type)) return "cs.registry-integration";
        if ("GenerateAgentReview".equals(type)) return AGENT_REVIEWS;
        if (ACTION_COMMAND_TYPES.contains(type)) {
            return COMMANDS;
        }
        if (RESULT_EVENT_TYPES.contains(type)) {
            return RESULTS;
        }
        if (INGRESS_EVENT_TYPES.contains(type)) {
            return INTEGRATION;
        }
        if (RUN_COMMAND_TYPES.contains(type)) {
            return RUN_COMMANDS;
        }
        if ("ExecuteReviewRun".equals(type) || "ExecuteUntrustedReviewRun".equals(type)) return REVIEW_RUNS;
        if (RUN_CONTROL_TYPES.contains(type)) {
            return RUN_CONTROL;
        }
        if (RUN_RESULT_TYPES.contains(type)) {
            return RUN_RESULTS;
        }
        if ("RunWorkVerified".equals(type)) return RUN_VERIFICATIONS;
        if ("Describe".equals(type)) return HARNESS_IMAGE_COMMANDS;
        if ("Described".equals(type)) return HARNESS_IMAGE_RESULTS;
        if (HARNESS_SIGN_IN_COMMAND_TYPES.contains(type)) return HARNESS_SIGN_IN_COMMANDS;
        if (HARNESS_SIGN_IN_RESULT_TYPES.contains(type)) return HARNESS_SIGN_IN_RESULTS;
        return COMMANDS;
    }
}
