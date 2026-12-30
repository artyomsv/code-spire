package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.factory.FixTargets;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.checks.ReviewStartGate;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.ws.rs.ClientErrorException;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.core.Response;
import org.jboss.logging.Logger;

import java.util.Locale;
import java.util.Optional;

/**
 * Restarts an existing review's pipeline on its stored commit — the operator-triggered analog of the
 * {@code /review} PR command (backlog B4). It drives the ReviewLifecycle with {@code force=true}
 * ("a commit superseding itself = restart the run"), so it re-runs even on the same commit that a
 * normal re-register would treat as an idempotent no-op.
 *
 * <p>Because the worker caches the completed LLM result (and posted-comment slots) in its own
 * idempotency table and re-emits them for the same (reviewId, commit), a force re-request alone would
 * replay the stale result. So the worker claims are cleared first — the LLM genuinely runs again and
 * fresh comments are posted. Previously-posted PR comments are NOT retracted (a future enhancement),
 * so re-running a review that already commented will add new comments alongside the old ones.
 */
@ApplicationScoped
public class ReviewRerunService {

    private static final Logger LOG = Logger.getLogger(ReviewRerunService.class);

    /** The trigger of a plain dashboard Re-run, which keeps the round count. */
    static final String RERUN = RecordCommand.RequestReview.TRIGGER_RERUN;

    /** The run a re-run asks for: the review, its stored commit and the trigger. */
    private record RoundRequest(String reviewId, String commit, String trigger) {
    }

    /** The one pull-request state a re-run may review. */
    private static final String OPEN = "OPEN";

    @Inject
    ReviewProjection projection;

    @Inject
    WorkerCredentials workerCredentials;

    @Inject
    dev.codespire.orchestrator.review.run.ReviewRoundLock rounds;

    /** Step 8b: an untrusted pull request's worker also reads its comments for link authors. */
    @Inject
    FixTargets targets;

    /** Admits the re-run's round and starts it, at once or after its checks (V121). */
    @Inject
    ReviewStartGate reviewStart;

    /** Where the round count starts: Re-run as full review starts it again (round-aware re-review slice 4). */
    @Inject
    dev.codespire.orchestrator.readmodel.ReviewRoundState roundState;

    /** A Re-run ends the review's automatic restarts: a later failure counts from the start. */
    @Inject
    dev.codespire.orchestrator.review.restart.ReviewRestarts restarts;

    /**
     * @return true if the run was (re)started; false if the aggregate declined it (should not happen
     *         with force=true).
     * @throws NotFoundException if the review has no usable repository/account mapping.
     */
    public boolean rerun(String workspace, String slug, long pr) {
        return restart(new RepoRef(workspace, slug), pr, RERUN);
    }

    /**
     * Re-run as full review (round-aware re-review slice 4): as {@link #rerun}, and the round count starts again, so the
     * run is round 1, a full review with a model call. Open and declined findings are kept. The count is reset before
     * the run is admitted, under the round lock: a forced request is always admitted, and a crash between the two still
     * leaves round 1 for the next run.
     */
    public boolean rerunFull(String workspace, String slug, long pr) {
        return restart(new RepoRef(workspace, slug), pr, RecordCommand.RequestReview.TRIGGER_RERUN_FULL);
    }

    @Inject dev.codespire.orchestrator.lifecycle.ReviewLifecycleService lifecycle;
    @Inject dev.codespire.orchestrator.review.checks.RevivedHeadClaims headClaims;

    public record FetchTarget(RepoRef repo, long pr, String head) {}

    /**
     * Called under the round lock for an already registered factory pull request. The trigger is durable in
     * ReviewRequested. Recover an admission interrupted before its receipt without buying a second round.
     *
     * <p>Nothing is deleted before the append is accepted: a declined Continue must leave the round that won as it is.
     * After it only the worker's claims on this head go, before the round's first command. A webhook's newer round is at
     * another commit. An old automatic restart needs no removal: it ends when it finds the newer round.
     *
     * @param seen the review the caller decided on; a webhook of an immediate review takes no lock, so the append checks it
     * @return the round, or 0 when the review is no longer the seen one
     */
    public int resumeHolding(FetchTarget target, String trigger, ReviewState seen) {
        RepoRef repo = target.repo();
        long pr = target.pr();
        String head = target.head();
        String id = ReviewIds.reviewId(repo, pr);
        if (projection.archived(id)) return 0;
        refuseUnlessOpen(id);
        String credential = scmCredentialFor(id);
        boolean untrusted = targets.isUntrustedReview(id);
        ReviewState state = lifecycle.currentState(id);
        var admission = new ReviewStartGate.Admission(id,
                new RecordCommand.ContinueReview(head, trigger, seen.round(), seen.currentCommit()), untrusted);
        ReviewStartGate.AcceptedRun run;
        if (trigger.equals(state.runTrigger())) {
            if (!head.equals(state.currentCommit())) return 0;
            if (!state.isReviewing()) return state.round();
            run = reviewStart.recoverHolding(admission, state);
        } else {
            Optional<ReviewStartGate.AcceptedRun> accepted = reviewStart.admitHolding(admission);
            if (accepted.isEmpty()) return 0;
            run = accepted.orElseThrow();
        }
        headClaims.clearBefore(id, head, run.round());
        projection.markRerunStarted(id, run.round(), head);
        reviewStart.begin(new ActionCommand.FetchDiff(id, repo, pr, head, credential, untrusted), run);
        return run.round();
    }

    private boolean restart(RepoRef repo, long pr, String trigger) {
        String workspace = repo.workspace();
        String slug = repo.slug();
        String reviewId = ReviewIds.reviewId(repo, pr);
        // Archived means retired. This path is REST, not an integration event, so the saga's gate
        // never sees it — and the first act of the round below (clearWorkerIdempotency) deletes ALL claims for the
        // review, including the archived-notice claim that is supposed to fire once ever.
        if (projection.archived(reviewId)) {
            throw new ClientErrorException(Response.status(Response.Status.CONFLICT)
                    .entity("This review is archived. Unarchive it before re-running.").build());
        }
        refuseUnlessOpen(reviewId);
        String commit = projection.commitOf(reviewId)
                .orElseThrow(() -> new NotFoundException(
                        "No review for " + workspace + "/" + slug + "#" + pr));
        String scmCredential = scmCredentialFor(reviewId);

        boolean untrusted = targets.isUntrustedReview(reviewId);
        Optional<ReviewStartGate.AcceptedRun> run = rounds.holding(reviewId,
                () -> requestRound(new RoundRequest(reviewId, commit, trigger), untrusted));
        if (run.isEmpty()) {
            return false;
        }
        reviewStart.begin(new ActionCommand.FetchDiff(reviewId, repo, pr, commit, scmCredential, untrusted), run.orElseThrow());
        LOG.infof("Re-run (%s) requested for %s on commit %s", trigger, reviewId, commit);
        return true;
    }

    /**
     * A merged or closed pull request is never reviewed again (live on spired.dev #468): the run its re-run admits is
     * cancelled at dispatch, as a close cancels every run, and the review was left "reviewing" for good. Refused here,
     * before the worker claims are cleared, with the reason the dashboard shows. No row is the 404 below, not this.
     */
    private void refuseUnlessOpen(String reviewId) {
        Optional<String> prState = targets.forReview(reviewId).map(FixTargets.PushTarget::prState);
        if (prState.isEmpty() || OPEN.equals(prState.orElseThrow())) {
            return;
        }
        String state = prState.orElseThrow().toLowerCase(Locale.ROOT);
        throw new ClientErrorException(Response.status(Response.Status.CONFLICT)
                .entity("This pull request is " + state + ", so it cannot be reviewed again. "
                        + "Reopen it on the forge before re-running.").build());
    }

    /**
     * Brokered by REVIEW so a workspace shared across SCMs resolves the right provider (the review's stored SCM type),
     * not just the oldest by name.
     */
    private String scmCredentialFor(String reviewId) {
        return workerCredentials.packForReview(reviewId)
                .orElseThrow(() -> new NotFoundException("No usable Reviewer account is selected for this review. "
                        + "Repair its repository mapping and select an enabled Reviewer under Settings -> Repositories."));
    }

    /**
     * The next round and its run token, under the review's round lock (review of PR #368, code-quality/H-1). A harness
     * outcome reads its round and acts under the same lock, so it never takes this round's number and token for the
     * round its answer belongs to: a forced re-run keeps the commit, which is all the outcome path's other checks see.
     * The run is admitted in the same critical section (V121), and its header write carries its round.
     *
     * <p>The pull request's state is read again first: a close takes this lock too ({@link PullRequestClose}), and a
     * re-run that waited for it must start no round and delete nothing (artyomsv/code-spire#777).
     */
    private Optional<ReviewStartGate.AcceptedRun> requestRound(RoundRequest request, boolean untrusted) {
        String reviewId = request.reviewId();
        refuseUnlessOpen(reviewId);
        // Drop the worker's cached result + comment claims BEFORE re-requesting, so the worker re-runs
        // the LLM instead of re-emitting the stored result. This is what makes a re-run a genuinely
        // SECOND paid call on an unchanged (reviewId, commit) — the ledger identity has to move with it
        // (CallRefs.reviewSlot), or the second call's charges collide with the first's and are dropped.
        projection.clearWorkerIdempotency(reviewId);
        if (RecordCommand.RequestReview.resetsRounds(request.trigger())) {
            roundState.resetRounds(reviewId, null);
        }
        restarts.forget(reviewId);
        Optional<ReviewStartGate.AcceptedRun> run = reviewStart.admitHolding(new ReviewStartGate.Admission(reviewId,
                new RecordCommand.RequestReview(request.commit(), request.trigger(), true), untrusted));
        if (run.isPresent()) {
            projection.markRerunStarted(reviewId, run.orElseThrow().round());
        }
        return run;
    }
}
