package dev.codespire.worker.pipeline;

import dev.codespire.contract.command.ActionCommand.FinishHarnessReview;
import dev.codespire.contract.command.ActionCommand.PrepareHarnessReview;
import dev.codespire.contract.port.DiffSource;
import dev.codespire.contract.review.DecidedFinding;
import dev.codespire.contract.review.PriorRun;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.scm.FilePatch;
import dev.codespire.contract.scm.PullRequest;
import dev.codespire.worker.adapters.WorkerScmClients;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Map;

/**
 * The re-review scope bound on the harness path (review quality increment 3). The prepare knows the prior head (its
 * command carries the prior run, a REVIEW too); the finish does not. So the prepare persists the head under its own
 * claim, and the finish reads it back to bound the parsed answer exactly as the API path does. Only a commit id is
 * stored, never a diff (ADR-011); the inter-head diff is fetched at finish.
 */
final class HarnessScope {

    private static final Logger LOG = Logger.getLogger(HarnessScope.class);
    /** What the delta claim holds when the round has no delta: a claim cannot hold null. */
    private static final String NO_DELTA = "-";

    private final CommentIdempotencyStore idempotency;
    private final WorkerScmClients scm;

    HarnessScope(CommentIdempotencyStore idempotency, WorkerScmClients scm) {
        this.idempotency = idempotency;
        this.scm = scm;
    }

    /** Leads the remembered head when the review of it did not read the whole change; a head never starts so. */
    private static final String INCOMPLETE = "incomplete:";

    static String scopeKey(int round) {
        return HarnessReviewWorker.CLAIM_PREFIX + "scope#" + round;
    }

    static String deltaKey(int round) {
        return HarnessReviewWorker.CLAIM_PREFIX + "delta#" + round;
    }

    /**
     * The head the agent may diff from ({@link #deltaFrom}), decided once per round (round-aware re-review, slice 2): a
     * redelivered prepare emits the first answer, which the orchestrator launched on, so the finish can name what the
     * agent read.
     */
    String deltaOnce(PrepareHarnessReview command, DiffSource source, PullRequest pr) {
        String key = deltaKey(command.round());
        switch (idempotency.claim(command.reviewId(), command.commit(), key)) {
            case CommentIdempotencyStore.Claim.AlreadyPosted already -> {
                return NO_DELTA.equals(already.postedRef()) ? null : already.postedRef();
            }
            case CommentIdempotencyStore.Claim.Post ignored -> { }
        }
        String from = deltaFrom(source, command, new ReviewBase(idempotency, source,
                ReviewBase.Target.of(command.reviewId(), pr)));
        idempotency.markPosted(command.reviewId(), command.commit(), key, from == null ? NO_DELTA : from);
        return from;
    }

    /**
     * The finished review naming the head its agent read the change from, for the posted round line (spec §7). The
     * launch gives the agent the prepare's delta only in a round after the first, so the same rule applies here.
     */
    ReviewResult named(FinishHarnessReview command, ReviewResult result) {
        String from = idempotency.postedFor(command.reviewId(), command.commit()).get(deltaKey(command.round()));
        boolean laterRound = command.reviewRound() != null && command.reviewRound().mode() != ReviewRound.Mode.FULL;
        return laterRound && from != null && !NO_DELTA.equals(from) ? result.withDeltaFrom(from) : result;
    }

    /** Persists the prior head once per round; a first review (no prior run) stores nothing and is never bounded. */
    void remember(PrepareHarnessReview command) {
        rememberDeclined(command);
        if (command.priorRun() == null || command.priorRun().headCommit() == null) {
            return;
        }
        String key = scopeKey(command.round());
        switch (idempotency.claim(command.reviewId(), command.commit(), key)) {
            case CommentIdempotencyStore.Claim.AlreadyPosted ignored -> { }
            case CommentIdempotencyStore.Claim.Post ignored ->
                    idempotency.markPosted(command.reviewId(), command.commit(), key,
                            (command.priorRun().complete() ? "" : INCOMPLETE) + command.priorRun().headCommit());
        }
    }

    /**
     * The head a harness agent may diff from in a later round (round-aware re-review, slice 2), or null for the whole
     * change. Only when the last posted review read the whole change, the forge confirms the head is an ancestor (so
     * the commit is in the agent's checkout; a forge that cannot say, Bitbucket, gets none), the change since it
     * touches the pull request's files, and the target branch did not move back since that review ({@link ReviewBase}).
     * Never throws: a fault is the whole change. The orchestrator uses it only from round 2, and the finish still
     * bounds the answer to the pull request's lines.
     */
    static String deltaFrom(DiffSource source, PrepareHarnessReview command, ReviewBase base) {
        if (command.priorRun() == null || !command.priorRun().complete()
                || !dev.codespire.contract.llm.RoundPrompts.isCommitId(command.priorRun().headCommit())) {
            return null;
        }
        String priorHead = command.priorRun().headCommit();
        try {
            if (!source.isAncestor(command.repo(), priorHead, command.commit()).orElse(false)) {
                return null;
            }
            ReconcileSteps.ReviewAt at = new ReconcileSteps.ReviewAt(command.repo(), command.prId(), command.commit());
            InterHeadDiff diff = InterHeadDiff.fetch(source, at, priorHead);
            InterHeadDiff cut = InterHeadDiff.withinPullRequest(diff,
                    PullRequestLines.files(source, command.repo(), command.prId(), command.commit(), diff));
            return base.limit(cut) instanceof InterHeadDiff.Changed changed && changed.cut()
                    && !changed.patches().isEmpty() ? priorHead : null;
        } catch (RuntimeException e) {
            LOG.infof("No delta for %s: %s", command.reviewId(), e.getClass().getSimpleName());
            return null;
        }
    }

    /**
     * The parsed answer bounded to lines changed since the remembered head. No remembered head means a first review,
     * or a round an older worker prepared: the answer is returned as it is.
     */
    ReviewResult bound(FinishHarnessReview command, ReviewResult parsed) {
        Map<String, String> kept = idempotency.postedFor(command.reviewId(), command.commit());
        List<DecidedFinding> declined = DeclinedMatch.read(
                idempotency.payload(command.reviewId(), command.commit(), declinedKey(command.round())));
        String remembered = kept.get(scopeKey(command.round()));
        if (remembered == null) {
            LOG.debugf("No remembered prior head for %s round %d: new findings are not bounded",
                    command.reviewId(), command.round());
            // Through the scope anyway: the round limit holds new findings even with no remembered head (slice 4).
            InterHeadDiff unbounded = new InterHeadDiff.NotBounded();
            return NewFindingScope.bound(DeclinedMatch.drop(parsed, declined, unbounded), unbounded,
                    command.reviewRound());
        }
        boolean complete = !remembered.startsWith(INCOMPLETE);
        String priorHead = complete ? remembered : remembered.substring(INCOMPLETE.length());
        ReconcileSteps.ReviewAt at = new ReconcileSteps.ReviewAt(command.repo(), command.prId(), command.commit());
        DiffSource source = scm.forCommand(command).diff();
        InterHeadDiff diff = InterHeadDiff.fetch(source, at, priorHead);
        List<FilePatch> files = PullRequestLines.files(source, command.repo(), command.prId(), command.commit(), diff);
        InterHeadDiff within = new ForcePushDelta(idempotency, source,
                new ReviewBase.Target(command.reviewId(), command.repo(), null))
                .recover(InterHeadDiff.withinPullRequest(diff, files), files);
        // Declined matches first, then the scope: a repeat of a declined finding never counts as held back.
        PriorRun prior = new PriorRun(priorHead, null, List.of()).withComplete(complete);
        return NewFindingScope.bound(DeclinedMatch.drop(parsed, declined, within),
                NewFindingScope.scopeOf(within, prior, command.reviewRound()), command.reviewRound());
    }

    /** Where the prepare keeps the pull request's declined findings for the finish (round-aware re-review, slice 3). */
    static String declinedKey(int round) {
        return HarnessReviewWorker.CLAIM_PREFIX + "declined#" + round;
    }

    /** Keeps the declined findings a finish matches new findings against; nothing when there are none. */
    private void rememberDeclined(PrepareHarnessReview command) {
        List<DecidedFinding> declined = command.priorRun() == null ? List.of() : command.priorRun().decided();
        if (declined.stream().noneMatch(d -> d.decline() != null)) {
            return;
        }
        String key = declinedKey(command.round());
        if (idempotency.claim(command.reviewId(), command.commit(), key) instanceof CommentIdempotencyStore.Claim.Post) {
            idempotency.markPosted(command.reviewId(), command.commit(), key, DeclinedMatch.write(declined));
        }
    }
}
