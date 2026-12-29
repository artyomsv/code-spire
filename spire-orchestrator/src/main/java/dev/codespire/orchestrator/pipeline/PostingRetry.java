package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.provider.ProviderClients;
import dev.codespire.orchestrator.provider.ReviewProviderResolver;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/** A manual retry grants another bounded posting allowance on exactly the displayed failure. */
@ApplicationScoped
public class PostingRetry {
    public record Binding(String reviewId, String head, String runToken, Integer revision) {}

    public static final class Refused extends RuntimeException {
        private final String operatorMessage;

        Refused(String reason) {
            super(reason);
            operatorMessage = switch (reason) {
                case MISSING -> MISSING;
                case UNREADABLE -> UNREADABLE;
                case CLOSED -> CLOSED;
                case UNVERIFIED -> UNVERIFIED;
                default -> STALE;
            };
        }

        public String operatorMessage() { return operatorMessage; }
    }

    private static final String CLOSED = "The pull request is closed or its head changed.";
    private static final String UNVERIFIED = "Cannot verify the live pull request. Check the provider connection.";
    static final String STALE = "This posting failure is no longer current. Refresh the review.";
    static final String MISSING = "Posting cannot resume because the saved review is missing.";
    static final String UNREADABLE = "Posting cannot resume because the saved review is unreadable.";

    @Inject ReviewRoundLock rounds;
    @Inject PostPendingStore posts;
    @Inject ReviewLifecycleService lifecycle;
    @Inject ReviewProviderResolver providers;
    @Inject ProviderClients clients;
    @Inject dev.codespire.orchestrator.readmodel.ReviewProjection projection;

    public void retry(RepoRef repo, long pr, Binding expected) {
        String id = ReviewIds.reviewId(repo, pr);
        if (expected == null || !id.equals(expected.reviewId()) || expected.head() == null
                || expected.runToken() == null || expected.revision() == null || expected.revision() < 0) {
            throw new Refused(STALE);
        }
        rounds.holding(id, () -> {
            PostRun run = new PostRun(id, expected.head(), expected.runToken());
            posts.checkFailure(run, expected.revision());
            if (!openAt(repo, pr, expected.head())) {
                throw new Refused(CLOSED);
            }
            posts.resume(run, expected.revision(), round -> {
                if (lifecycle.handle(id, new RecordCommand.ResumePosting(run.commit(), round)).isEmpty()) {
                    throw new Refused(STALE);
                }
            });
            return true;
        });
        projection.postingChanged(id);
    }

    boolean openAt(RepoRef repo, long pr, String head) {
        try {
            return providers.resolveForReview(ReviewIds.reviewId(repo, pr))
                    .map(provider -> clients.diffSource(provider).fetchPullRequest(repo, pr).openAt(head))
                    .orElseThrow();
        } catch (RuntimeException unavailable) {
            throw new Refused(UNVERIFIED);
        }
    }
}
