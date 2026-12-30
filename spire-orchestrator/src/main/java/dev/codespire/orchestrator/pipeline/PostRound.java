package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.ReviewProjection;

/**
 * What ties a post to its round: the run's token, its claim round, and the summary comment it updates. The first two are
 * read before a result is applied: a read that fails later would leave the result half applied, and applying it again
 * loses the answers on declined threads.
 */
record PostRound(String runToken, int claimRound, String priorSummaryRef) {

    static PostRound read(ReviewProjection projection, ReviewLifecycleService lifecycle, ReviewGenerated e) {
        return new PostRound(projection.runTokenOf(e.reviewId()).orElse(null),
                lifecycle.currentState(e.reviewId()).claimRound(e.commit()), null);
    }

    PostRound updating(String summaryRef) {
        return new PostRound(runToken, claimRound, summaryRef);
    }
}
