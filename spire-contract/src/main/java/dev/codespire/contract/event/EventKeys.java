package dev.codespire.contract.event;

/**
 * Kafka partition key per integration event — everything about one PR is keyed
 * by its reviewId so cs.* topics preserve per-PR ordering (CONTRACT §9).
 */
public final class EventKeys {

    private EventKeys() {
    }

    public static String of(IntegrationEvent event) {
        return switch (event) {
            case IntegrationEvent.PullRequestEventReceived e -> ReviewIds.reviewId(e.repo(), e.prId());
            case IntegrationEvent.PullRequestClosed e -> ReviewIds.reviewId(e.repo(), e.prId());
            case IntegrationEvent.ManualCommandReceived e -> ReviewIds.reviewId(e.repo(), e.prId());
            case IntegrationEvent.AuthorReplied e -> e.reviewId();
            case IntegrationEvent.PushReceived e -> e.repo().full();
            case IntegrationEvent.RepositoryActivity e -> e.repo().full();
            case IntegrationEvent.ChecksChanged e -> e.repo().full();
            case IntegrationEvent.DiffFetched e -> e.reviewId();
            case IntegrationEvent.ContextRequested e -> e.request().reviewId();
            case IntegrationEvent.ContextContributed e -> e.reviewId();
            case IntegrationEvent.ContextAssembled e -> e.reviewId();
            case IntegrationEvent.ReviewGenerated e -> e.reviewId();
            case IntegrationEvent.FindingsVerified e -> e.reviewId();
            case IntegrationEvent.AgentsPlanned e -> e.reviewId();
            case IntegrationEvent.AgentReviewGenerated e -> e.reviewId();
            case IntegrationEvent.FindingsMerged e -> e.reviewId();
            case IntegrationEvent.ReviewFailed e -> e.reviewId();
            case IntegrationEvent.PostProgress e -> e.reviewId();
            case IntegrationEvent.CommentsPosted e -> e.reviewId();
            case IntegrationEvent.FollowUpGenerated e -> e.reviewId();
            case IntegrationEvent.FollowUpPosted e -> e.reviewId();
            case IntegrationEvent.FollowUpDeclined e -> e.reviewId();
            case IntegrationEvent.TurnCapNotified e -> e.reviewId();
            case IntegrationEvent.ArchivedNotified e -> e.reviewId();
            case IntegrationEvent.FindingConfirmed e -> e.reviewId();
            case IntegrationEvent.FindingRefused e -> e.reviewId();
            case IntegrationEvent.HarnessReviewPrepared e -> e.reviewId();
            case IntegrationEvent.HarnessReviewGenerated e -> e.reviewId();
            case IntegrationEvent.HarnessReviewFailed e -> e.reviewId();
            case IntegrationEvent.HarnessReplyPrepared e -> e.reviewId();
            case IntegrationEvent.ChecksFailedLabelled e -> e.reviewId();
        };
    }
}
