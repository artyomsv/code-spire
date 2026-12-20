package dev.codespire.orchestrator.repository;

import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.contract.review.ReviewDepth;

import java.util.UUID;

/**
 * Selected accounts are visible even when disabled; this view never decrypts a credential.
 *
 * @param reviewLlmProviderId the LLM provider this repository's reviews and replies use; null means the
 *                            global default
 * @param reviewLlmModel      the model used with {@code reviewLlmProviderId}; null exactly when that is null
 * @param reviewHarness       the harness this repository's reviews run on (harness reviews, step 5); null means
 *                            the API
 * @param blockApprovalAt     the lowest severity whose open finding blocks approval and a factory land (V115)
 * @param verdictLabels       whether each posted review sets one {@code review: } label from its decided verdict (V120)
 * @param startReview         whether a review of a new head starts at once or after its checks finish (V121)
 * @param reviewDepth         how the review's agents run on the API path (V130)
 * @param agentFailure        what a review does when one of its separate agents does not finish (V130)
 * @param majorBlocksFromRound the round from which only Major and above is posted and blocks (V134)
 * @param blockersFromRound   the round from which a new finding is posted only when it is a Blocker (V146)
 * @param documentsMayBlock   whether a finding in a document may hold the pull request (V146)
 * @param checksScope         which checks "After checks finish" waits for: the required ones or all of them (V150)
 */
public record RepositoryView(UUID id, String scmType, String forgeOrigin, String workspace,
                             String slug, boolean enabled, long revision, Account reviewer, Account factory,
                             boolean reviewerMayApprove, UUID reviewLlmProviderId, String reviewLlmModel,
                             ReviewHarness reviewHarness, BlockApprovalAt blockApprovalAt, boolean verdictLabels,
                             StartReview startReview, ReviewDepth reviewDepth, AgentFailurePolicy agentFailure,
                             int majorBlocksFromRound, int blockersFromRound, boolean documentsMayBlock,
                             CheckScope checksScope) {
    public record Account(UUID id, String name, String role, String handle, String state) { }

    /** Call sites from before "Wait for" existed (V150): the required checks. */
    public RepositoryView(UUID id, String scmType, String forgeOrigin, String workspace,
                          String slug, boolean enabled, long revision, Account reviewer, Account factory,
                          boolean reviewerMayApprove, UUID reviewLlmProviderId, String reviewLlmModel,
                          ReviewHarness reviewHarness, BlockApprovalAt blockApprovalAt, boolean verdictLabels,
                          StartReview startReview, ReviewDepth reviewDepth, AgentFailurePolicy agentFailure,
                          int majorBlocksFromRound, int blockersFromRound, boolean documentsMayBlock) {
        this(id, scmType, forgeOrigin, workspace, slug, enabled, revision, reviewer, factory, reviewerMayApprove,
                reviewLlmProviderId, reviewLlmModel, reviewHarness, blockApprovalAt, verdictLabels, startReview,
                reviewDepth, agentFailure, majorBlocksFromRound, blockersFromRound, documentsMayBlock,
                ChecksScopeChoice.DEFAULT);
    }

    /** Call sites from before the severity ladder existed (V134, V146): its defaults. */
    public RepositoryView(UUID id, String scmType, String forgeOrigin, String workspace,
                          String slug, boolean enabled, long revision, Account reviewer, Account factory,
                          boolean reviewerMayApprove, UUID reviewLlmProviderId, String reviewLlmModel,
                          ReviewHarness reviewHarness, BlockApprovalAt blockApprovalAt, boolean verdictLabels,
                          StartReview startReview, ReviewDepth reviewDepth, AgentFailurePolicy agentFailure) {
        this(id, scmType, forgeOrigin, workspace, slug, enabled, revision, reviewer, factory, reviewerMayApprove,
                reviewLlmProviderId, reviewLlmModel, reviewHarness, blockApprovalAt, verdictLabels, startReview,
                reviewDepth, agentFailure, MajorBlocksFromRound.DEFAULT, BlockersFromRound.DEFAULT, false);
    }

    /** Call sites from before the review agent settings existed (V130): Economy, posting what finished. */
    public RepositoryView(UUID id, String scmType, String forgeOrigin, String workspace,
                          String slug, boolean enabled, long revision, Account reviewer, Account factory,
                          boolean reviewerMayApprove, UUID reviewLlmProviderId, String reviewLlmModel,
                          ReviewHarness reviewHarness, BlockApprovalAt blockApprovalAt, boolean verdictLabels,
                          StartReview startReview) {
        this(id, scmType, forgeOrigin, workspace, slug, enabled, revision, reviewer, factory, reviewerMayApprove,
                reviewLlmProviderId, reviewLlmModel, reviewHarness, blockApprovalAt, verdictLabels, startReview,
                ReviewDepth.DEFAULT, AgentFailurePolicy.DEFAULT);
    }

    /** Call sites from before "Start review" existed (V121); reviews start at once. */
    public RepositoryView(UUID id, String scmType, String forgeOrigin, String workspace,
                          String slug, boolean enabled, long revision, Account reviewer, Account factory,
                          boolean reviewerMayApprove, UUID reviewLlmProviderId, String reviewLlmModel,
                          ReviewHarness reviewHarness, BlockApprovalAt blockApprovalAt, boolean verdictLabels) {
        this(id, scmType, forgeOrigin, workspace, slug, enabled, revision, reviewer, factory, reviewerMayApprove,
                reviewLlmProviderId, reviewLlmModel, reviewHarness, blockApprovalAt, verdictLabels, StartReview.DEFAULT);
    }

    /** Call sites from before "Verdict labels" existed (V120); labels are off. */
    public RepositoryView(UUID id, String scmType, String forgeOrigin, String workspace,
                          String slug, boolean enabled, long revision, Account reviewer, Account factory,
                          boolean reviewerMayApprove, UUID reviewLlmProviderId, String reviewLlmModel,
                          ReviewHarness reviewHarness, BlockApprovalAt blockApprovalAt) {
        this(id, scmType, forgeOrigin, workspace, slug, enabled, revision, reviewer, factory,
                reviewerMayApprove, reviewLlmProviderId, reviewLlmModel, reviewHarness, blockApprovalAt, false);
    }

    /** Call sites from before the review model moved off the provider; no model of their own. */
    public RepositoryView(UUID id, String scmType, String forgeOrigin, String workspace, String slug,
                          boolean enabled, long revision, Account reviewer, Account factory,
                          boolean reviewerMayApprove, UUID reviewLlmProviderId, ReviewHarness reviewHarness,
                          BlockApprovalAt blockApprovalAt) {
        this(id, scmType, forgeOrigin, workspace, slug, enabled, revision, reviewer, factory,
                reviewerMayApprove, reviewLlmProviderId, null, reviewHarness, blockApprovalAt);
    }

    /**
     * This view with another API choice, every other component carried over. The one place besides the canonical
     * constructor that lists every component, so a component added later is not dropped by a rebuild.
     */
    public RepositoryView withReviewLlm(UUID providerId, String model) {
        return new RepositoryView(id, scmType, forgeOrigin, workspace, slug, enabled, revision, reviewer, factory,
                reviewerMayApprove, providerId, model, reviewHarness, blockApprovalAt, verdictLabels, startReview,
                reviewDepth, agentFailure, majorBlocksFromRound, blockersFromRound, documentsMayBlock, checksScope);
    }

    /** Call sites from before "Block approval at" existed; they block at {@code BLOCKER}. */
    public RepositoryView(UUID id, String scmType, String forgeOrigin, String workspace, String slug,
                          boolean enabled, long revision, Account reviewer, Account factory,
                          boolean reviewerMayApprove, UUID reviewLlmProviderId, ReviewHarness reviewHarness) {
        this(id, scmType, forgeOrigin, workspace, slug, enabled, revision, reviewer, factory,
                reviewerMayApprove, reviewLlmProviderId, reviewHarness, BlockApprovalAt.DEFAULT);
    }

    /** Call sites from before the review harness existed; null means the API. */
    public RepositoryView(UUID id, String scmType, String forgeOrigin, String workspace, String slug,
                          boolean enabled, long revision, Account reviewer, Account factory,
                          boolean reviewerMayApprove, UUID reviewLlmProviderId) {
        this(id, scmType, forgeOrigin, workspace, slug, enabled, revision, reviewer, factory,
                reviewerMayApprove, reviewLlmProviderId, null);
    }

    /** Call sites from before the review provider existed; null means the global default. */
    public RepositoryView(UUID id, String scmType, String forgeOrigin, String workspace, String slug,
                          boolean enabled, long revision, Account reviewer, Account factory,
                          boolean reviewerMayApprove) {
        this(id, scmType, forgeOrigin, workspace, slug, enabled, revision, reviewer, factory,
                reviewerMayApprove, null);
    }

    /** Test fixtures from before the setting existed (ADR-047). */
    public RepositoryView(UUID id, String scmType, String forgeOrigin, String workspace, String slug,
                          boolean enabled, long revision, Account reviewer, Account factory) {
        this(id, scmType, forgeOrigin, workspace, slug, enabled, revision, reviewer, factory, true);
    }
}
