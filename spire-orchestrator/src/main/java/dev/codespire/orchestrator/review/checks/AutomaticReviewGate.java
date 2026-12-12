package dev.codespire.orchestrator.review.checks;

import dev.codespire.orchestrator.factory.FixTargets;
import dev.codespire.orchestrator.pipeline.PullRequestAuthors;
import dev.codespire.orchestrator.policy.ReviewPolicy;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import java.util.Optional;

/**
 * What a review started with no person and no forge event must pass: a skipped head revived ({@link SkippedRunRevival})
 * and a failed review restarted. Read under the review's round lock, so an archive or a close before it is honoured.
 */
@ApplicationScoped
public class AutomaticReviewGate {

    private static final String OPEN = "OPEN";

    @Inject
    ReviewProjection projection;

    @Inject
    ReviewPolicy policy;

    /** The review row's pull request state. */
    @Inject
    FixTargets targets;

    @Inject
    PullRequestAuthors authors;

    /** Why the review may not start. {@code lasting}: the pull request is over for the reviewer; else it can change. */
    public record Refusal(String reason, boolean lasting) {
    }

    /** Why an automatic review of this pull request may not start now, or empty when it may. */
    public Optional<Refusal> refusal(String reviewId) {
        if (projection.archived(reviewId)) return lasting("the review is archived");
        if (!pullRequestOpen(reviewId)) return lasting("the pull request is not open");
        if (policy.observeOnly()) return passing("the deployment is in Observe mode");
        if (!authors.admitsStoredAuthor(reviewId)) return passing("its author is not in the reviewer's allowlist");
        return Optional.empty();
    }

    private static Optional<Refusal> lasting(String reason) {
        return Optional.of(new Refusal(reason, true));
    }

    private static Optional<Refusal> passing(String reason) {
        return Optional.of(new Refusal(reason, false));
    }

    /** No row reads as open, as the dashboard Re-run reads it. */
    private boolean pullRequestOpen(String reviewId) {
        return targets.forReview(reviewId).map(FixTargets.PushTarget::prState).map(OPEN::equals).orElse(true);
    }
}
