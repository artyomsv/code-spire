package dev.codespire.orchestrator.web;

import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.readmodel.ArchiveOutcome;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

/**
 * Archives a review under its round lock. A revival of a skipped run (SkippedRunRevival) checks "not archived" and
 * admits its round under the same lock, so an archive is never followed by a review that starts after it.
 */
@ApplicationScoped
public class ReviewArchive {

    @Inject
    ReviewProjection projection;

    @Inject
    ReviewRoundLock rounds;

    public ArchiveOutcome archive(String workspace, String slug, long pr) {
        String reviewId = ReviewIds.reviewId(new RepoRef(workspace, slug), pr);
        return rounds.holding(reviewId, () -> projection.archiveReview(workspace, slug, pr));
    }
}
