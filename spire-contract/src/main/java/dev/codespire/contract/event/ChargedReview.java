package dev.codespire.contract.event;

import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.ReviewResult;
import java.util.List;

/** A worker's answer that holds a whole review, every model call of which an earlier event or this one charged. */
public interface ChargedReview {
    String reviewId();

    long prId();

    String commit();

    int run();

    ReviewResult result();

    List<FindingVerdict> verdicts();

    /** The {@code ReviewGenerated} that the next step reads: the same review with no usage, so nothing is charged twice. */
    default IntegrationEvent.ReviewGenerated asGenerated() {
        return new IntegrationEvent.ReviewGenerated(reviewId(), prId(), commit(), result(), verdicts(), null, run());
    }
}
