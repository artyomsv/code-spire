package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.FinishHarnessReview;
import dev.codespire.contract.command.ActionCommand.PrepareHarnessReview;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.worker.adapters.WorkerScmClients;
import org.jboss.logging.Logger;

/**
 * The re-review scope bound on the harness path (review quality increment 3). The prepare knows the prior head (its
 * command carries the prior run, a REVIEW too); the finish does not. So the prepare persists the head under its own
 * claim, and the finish reads it back to bound the parsed answer exactly as the API path does. Only a commit id is
 * stored, never a diff (ADR-011); the inter-head diff is fetched at finish.
 */
final class HarnessScope {

    private static final Logger LOG = Logger.getLogger(HarnessScope.class);

    private final CommentIdempotencyStore idempotency;
    private final WorkerScmClients scm;

    HarnessScope(CommentIdempotencyStore idempotency, WorkerScmClients scm) {
        this.idempotency = idempotency;
        this.scm = scm;
    }

    static String scopeKey(int round) {
        return HarnessReviewWorker.CLAIM_PREFIX + "scope#" + round;
    }

    /** Persists the prior head once per round; a first review (no prior run) stores nothing and is never bounded. */
    void remember(PrepareHarnessReview command) {
        if (command.priorRun() == null || command.priorRun().headCommit() == null) {
            return;
        }
        String key = scopeKey(command.round());
        switch (idempotency.claim(command.reviewId(), command.commit(), key)) {
            case CommentIdempotencyStore.Claim.AlreadyPosted ignored -> { }
            case CommentIdempotencyStore.Claim.Post ignored ->
                    idempotency.markPosted(command.reviewId(), command.commit(), key, command.priorRun().headCommit());
        }
    }

    /**
     * The parsed answer bounded to lines changed since the remembered head. No remembered head means a first review,
     * or a round an older worker prepared: the answer is returned as it is.
     */
    ReviewResult bound(FinishHarnessReview command, ReviewResult parsed) {
        String priorHead = idempotency.postedFor(command.reviewId(), command.commit()).get(scopeKey(command.round()));
        if (priorHead == null) {
            LOG.debugf("No remembered prior head for %s round %d: new findings are not bounded",
                    command.reviewId(), command.round());
            return parsed;
        }
        ReconcileSteps.ReviewAt at = new ReconcileSteps.ReviewAt(command.repo(), command.prId(), command.commit());
        DiffSource source = scm.forCommand(command).diff();
        InterHeadDiff diff = InterHeadDiff.fetch(source, at, priorHead);
        return NewFindingScope.bound(parsed, InterHeadDiff.withinPullRequest(diff,
                PullRequestLines.files(source, command.repo(), command.prId(), command.commit(), diff)),
                command.reviewRound());
    }
}
