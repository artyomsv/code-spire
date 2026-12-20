package dev.codespire.orchestrator.repository;

import java.util.UUID;

/**
 * Credentials stay on accounts; a repository input carries selected account ids only.
 *
 * @param reviewLlmProviderId the LLM provider this repository's reviews and replies use; null means the
 *                            global default
 * @param reviewLlmModel      the model this repository's reviews use with {@code reviewLlmProviderId}; both null (the
 *                            global default) or both set
 * @param reviewHarness       the harness this repository's reviews run on (harness reviews, step 5); null means
 *                            the API, on {@code reviewLlmProviderId} or the global default
 * @param blockApprovalAt     "Block approval at" (V115) as sent: {@code BLOCKER}, {@code MAJOR} or {@code MINOR};
 *                            null means {@code BLOCKER}, like a null {@code reviewerMayApprove} means on. A String,
 *                            not the enum, so an unknown value is refused with its reason (400) by
 *                            {@link BlockApprovalAt#parse}, where the JSON reader would refuse it without one
 * @param verdictLabels       "Verdict labels" (V120): each posted review sets one {@code review: } label from its
 *                            decided verdict. Null on create means off; null on update keeps the stored value
 * @param startReview         "Start review" (V121): {@code IMMEDIATELY} or {@code AFTER_CHECKS}, as sent. Null on create
 *                            means {@code IMMEDIATELY}; null on update keeps the stored value
 * @param reviewDepth         "Review depth" (V130): {@code ECONOMY}, {@code STANDARD} or {@code THOROUGH}, as sent. Null
 *                            on create means {@code ECONOMY}; null on update keeps the stored value
 * @param agentFailure        "When an agent fails" (V130): {@code POST_WHAT_FINISHED} or {@code FAIL_REVIEW}, as sent.
 *                            Null on create means {@code POST_WHAT_FINISHED}; null on update keeps the stored value
 * @param majorBlocksFromRound "Only Major and above block from round" (V134): 0 (never) or 2 to 6. Null on create means
 *                            {@link MajorBlocksFromRound#DEFAULT}; null on update keeps the stored value
 * @param blockersFromRound   "Only Blockers block from round" (V146): 0 (never) or 2 to 20. Null on create means
 *                            {@link BlockersFromRound#DEFAULT}; null on update keeps the stored value
 * @param documentsMayBlock   "Documents can block approval" (V146). Null on create means off; null on update keeps the
 *                            stored value
 * @param checksScope         "Wait for" under "After checks finish" (V150): {@code REQUIRED} or {@code ALL}, as sent.
 *                            Null on create means {@code REQUIRED}; null on update keeps the stored value
 */
public record RepositoryInput(String scmType, String forgeOrigin, String workspace, String slug,
                              Boolean enabled, UUID reviewerAccountId, UUID factoryAccountId,
                              Boolean reviewerMayApprove, UUID reviewLlmProviderId, String reviewLlmModel,
                              ReviewHarness reviewHarness, String blockApprovalAt, Boolean verdictLabels,
                              String startReview, String reviewDepth, String agentFailure, Integer majorBlocksFromRound,
                              Integer blockersFromRound, Boolean documentsMayBlock, String checksScope) {

    /** Call sites from before "Wait for" existed (V150); null means required checks on create and unchanged on update. */
    public RepositoryInput(String scmType, String forgeOrigin, String workspace, String slug,
                           Boolean enabled, UUID reviewerAccountId, UUID factoryAccountId,
                           Boolean reviewerMayApprove, UUID reviewLlmProviderId, String reviewLlmModel,
                           ReviewHarness reviewHarness, String blockApprovalAt, Boolean verdictLabels,
                           String startReview, String reviewDepth, String agentFailure, Integer majorBlocksFromRound,
                           Integer blockersFromRound, Boolean documentsMayBlock) {
        this(scmType, forgeOrigin, workspace, slug, enabled, reviewerAccountId, factoryAccountId, reviewerMayApprove,
                reviewLlmProviderId, reviewLlmModel, reviewHarness, blockApprovalAt, verdictLabels, startReview,
                reviewDepth, agentFailure, majorBlocksFromRound, blockersFromRound, documentsMayBlock, null);
    }

    /** Call sites from before the severity ladder existed (V146); null means the defaults or unchanged. */
    public RepositoryInput(String scmType, String forgeOrigin, String workspace, String slug,
                           Boolean enabled, UUID reviewerAccountId, UUID factoryAccountId,
                           Boolean reviewerMayApprove, UUID reviewLlmProviderId, String reviewLlmModel,
                           ReviewHarness reviewHarness, String blockApprovalAt, Boolean verdictLabels,
                           String startReview, String reviewDepth, String agentFailure, Integer majorBlocksFromRound) {
        this(scmType, forgeOrigin, workspace, slug, enabled, reviewerAccountId, factoryAccountId, reviewerMayApprove,
                reviewLlmProviderId, reviewLlmModel, reviewHarness, blockApprovalAt, verdictLabels, startReview,
                reviewDepth, agentFailure, majorBlocksFromRound, null, null);
    }

    /** Call sites from before "Only Major and above block from round" existed (V134); null means the default or unchanged. */
    public RepositoryInput(String scmType, String forgeOrigin, String workspace, String slug,
                           Boolean enabled, UUID reviewerAccountId, UUID factoryAccountId,
                           Boolean reviewerMayApprove, UUID reviewLlmProviderId, String reviewLlmModel,
                           ReviewHarness reviewHarness, String blockApprovalAt, Boolean verdictLabels,
                           String startReview, String reviewDepth, String agentFailure) {
        this(scmType, forgeOrigin, workspace, slug, enabled, reviewerAccountId, factoryAccountId, reviewerMayApprove,
                reviewLlmProviderId, reviewLlmModel, reviewHarness, blockApprovalAt, verdictLabels, startReview,
                reviewDepth, agentFailure, null);
    }

    /** Call sites from before the review agent settings existed (V130); null means the defaults or unchanged. */
    public RepositoryInput(String scmType, String forgeOrigin, String workspace, String slug,
                           Boolean enabled, UUID reviewerAccountId, UUID factoryAccountId,
                           Boolean reviewerMayApprove, UUID reviewLlmProviderId, String reviewLlmModel,
                           ReviewHarness reviewHarness, String blockApprovalAt, Boolean verdictLabels,
                           String startReview) {
        this(scmType, forgeOrigin, workspace, slug, enabled, reviewerAccountId, factoryAccountId, reviewerMayApprove,
                reviewLlmProviderId, reviewLlmModel, reviewHarness, blockApprovalAt, verdictLabels, startReview, null, null);
    }

    /** Call sites from before "Start review" existed (V121); null means at once on create and unchanged on update. */
    public RepositoryInput(String scmType, String forgeOrigin, String workspace, String slug,
                           Boolean enabled, UUID reviewerAccountId, UUID factoryAccountId,
                           Boolean reviewerMayApprove, UUID reviewLlmProviderId, String reviewLlmModel,
                           ReviewHarness reviewHarness, String blockApprovalAt, Boolean verdictLabels) {
        this(scmType, forgeOrigin, workspace, slug, enabled, reviewerAccountId, factoryAccountId, reviewerMayApprove,
                reviewLlmProviderId, reviewLlmModel, reviewHarness, blockApprovalAt, verdictLabels, null);
    }

    /** Call sites from before "Verdict labels" existed (V120); null means off on create and unchanged on update. */
    public RepositoryInput(String scmType, String forgeOrigin, String workspace, String slug,
                           Boolean enabled, UUID reviewerAccountId, UUID factoryAccountId,
                           Boolean reviewerMayApprove, UUID reviewLlmProviderId, String reviewLlmModel,
                           ReviewHarness reviewHarness, String blockApprovalAt) {
        this(scmType, forgeOrigin, workspace, slug, enabled, reviewerAccountId, factoryAccountId,
                reviewerMayApprove, reviewLlmProviderId, reviewLlmModel, reviewHarness, blockApprovalAt, null);
    }

    /** Call sites from before the review model moved off the provider; null means no model of their own. */
    public RepositoryInput(String scmType, String forgeOrigin, String workspace, String slug,
                           Boolean enabled, UUID reviewerAccountId, UUID factoryAccountId,
                           Boolean reviewerMayApprove, UUID reviewLlmProviderId, ReviewHarness reviewHarness,
                           String blockApprovalAt) {
        this(scmType, forgeOrigin, workspace, slug, enabled, reviewerAccountId, factoryAccountId,
                reviewerMayApprove, reviewLlmProviderId, null, reviewHarness, blockApprovalAt);
    }

    /**
     * This input with another API choice, every other component carried over. The one place besides the canonical
     * constructor that lists every component, so a component added later is not dropped by a rebuild.
     */
    public RepositoryInput withReviewLlm(UUID providerId, String model) {
        return new RepositoryInput(scmType, forgeOrigin, workspace, slug, enabled, reviewerAccountId, factoryAccountId,
                reviewerMayApprove, providerId, model, reviewHarness, blockApprovalAt, verdictLabels, startReview,
                reviewDepth, agentFailure, majorBlocksFromRound, blockersFromRound, documentsMayBlock, checksScope);
    }

    /** Call sites from before "Block approval at" existed; null means {@code BLOCKER}. */
    public RepositoryInput(String scmType, String forgeOrigin, String workspace, String slug,
                           Boolean enabled, UUID reviewerAccountId, UUID factoryAccountId,
                           Boolean reviewerMayApprove, UUID reviewLlmProviderId, ReviewHarness reviewHarness) {
        this(scmType, forgeOrigin, workspace, slug, enabled, reviewerAccountId, factoryAccountId,
                reviewerMayApprove, reviewLlmProviderId, reviewHarness, null);
    }

    /** Call sites from before the review harness existed; null means the API. */
    public RepositoryInput(String scmType, String forgeOrigin, String workspace, String slug,
                           Boolean enabled, UUID reviewerAccountId, UUID factoryAccountId,
                           Boolean reviewerMayApprove, UUID reviewLlmProviderId) {
        this(scmType, forgeOrigin, workspace, slug, enabled, reviewerAccountId, factoryAccountId,
                reviewerMayApprove, reviewLlmProviderId, null);
    }

    /** Call sites from before the review provider existed; null means the global default. */
    public RepositoryInput(String scmType, String forgeOrigin, String workspace, String slug,
                           Boolean enabled, UUID reviewerAccountId, UUID factoryAccountId,
                           Boolean reviewerMayApprove) {
        this(scmType, forgeOrigin, workspace, slug, enabled, reviewerAccountId, factoryAccountId,
                reviewerMayApprove, null);
    }

    /** Call sites from before the setting existed (ADR-047); null means true, like {@code enabled}. */
    public RepositoryInput(String scmType, String forgeOrigin, String workspace, String slug,
                           Boolean enabled, UUID reviewerAccountId, UUID factoryAccountId) {
        this(scmType, forgeOrigin, workspace, slug, enabled, reviewerAccountId, factoryAccountId, null);
    }
}
