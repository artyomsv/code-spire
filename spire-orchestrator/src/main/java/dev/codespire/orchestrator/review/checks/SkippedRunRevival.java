package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.command.ActionCommand.FetchDiff;
import dev.codespire.contract.command.RecordCommand.RequestReview;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.orchestrator.factory.FixTargets;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.Optional;

/**
 * Reviews a skipped head again once its checks read green: a CI job that failed and passed on a re-run of the same
 * commit (spired.dev, PR 530: a CodeQL job lost the Gradle plugin portal, passed on its re-run, and the review stayed
 * "Skipped: checks failed" until a person clicked Re-run). The new round is the dashboard Re-run's: a forced
 * {@code RequestReview} through the aggregate, admitted under the review's round lock, with the worker's cached result
 * cleared, so it waits for its own checks and starts on their green read.
 *
 * <p>It acts only while the aggregate still ends at that very skip: cancelled, on the skipped head, in the skipped
 * round. A new commit, a dashboard Re-run or another resolver's revival moves the round, so a second webhook, the
 * sweep or a replica finds nothing to do. A closed pull request and an archived review are never revived: a close
 * after a skip appends nothing to a cancelled aggregate, so only the review row says so.
 */
@ApplicationScoped
public class SkippedRunRevival {

    private static final Logger LOG = Logger.getLogger(SkippedRunRevival.class);
    /** The {@code ReviewRequested} trigger the review's history shows. */
    static final String TRIGGER = "checks-passed";
    static final String NOTE = "Checks passed after a CI re-run; reviewing again.";
    private static final String OPEN = "OPEN";

    @Inject
    ReviewProjection projection;

    @Inject
    ReviewLifecycleService lifecycle;

    @Inject
    ReviewRoundLock rounds;

    @Inject
    ReviewStartGate gate;

    @Inject
    WorkerCredentials credentials;

    /** The review row's pull request state. */
    @Inject
    FixTargets targets;

    /** Whether the review still ends at this skip, read without the forge: what decides if a check read is worth it. */
    public boolean stillSkipped(ChecksWait skipped) {
        return endsAt(lifecycle.currentState(skipped.reviewId()), skipped) && !projection.archived(skipped.reviewId());
    }

    /** Starts a new round on the skipped head; false when the review moved on, closed, or has no reviewer account. */
    public boolean revive(ChecksWait skipped) {
        String reviewId = skipped.reviewId();
        if (projection.archived(reviewId) || !pullRequestOpen(reviewId)) return false;
        Optional<String> credential = credentials.packForReview(reviewId);
        if (credential.isEmpty()) {
            LOG.warnf("review %s: the checks on %s passed, but no usable reviewer account can review it; select an"
                    + " enabled Reviewer under Settings -> Repositories", reviewId, skipped.head());
            return false;
        }
        Optional<ReviewStartGate.AcceptedRun> run = rounds.holding(reviewId, () -> admitIfStillSkipped(skipped));
        if (run.isEmpty()) return false;
        ReviewIds.Parsed review = ReviewIds.parse(reviewId);
        gate.begin(new FetchDiff(reviewId, review.repo(), review.prId(), skipped.head(), credential.orElseThrow(),
                skipped.untrusted()), run.orElseThrow());
        projection.appendEvent(reviewId, "integration", "ChecksPassedAfterSkip",
                "checks passed on " + skipped.head() + " after a re-run; round " + run.orElseThrow().round() + " starts");
        LOG.infof("review %s: the checks on %s passed after a skip; round %d reviews it", reviewId, skipped.head(),
                run.orElseThrow().round());
        return true;
    }

    /** Under the round lock, so a dashboard Re-run or a new commit admitted first is never followed by a second round. */
    private Optional<ReviewStartGate.AcceptedRun> admitIfStillSkipped(ChecksWait skipped) {
        String reviewId = skipped.reviewId();
        if (!endsAt(lifecycle.currentState(reviewId), skipped)) return Optional.empty();
        // The worker caches a result per (review, commit); an earlier round on this head would be replayed otherwise.
        projection.clearWorkerIdempotency(reviewId);
        Optional<ReviewStartGate.AcceptedRun> run = gate.admitHolding(new ReviewStartGate.Admission(reviewId,
                new RequestReview(skipped.head(), TRIGGER, true), skipped.untrusted()));
        run.ifPresent(accepted -> projection.markRerunStarted(reviewId, accepted.round(), NOTE));
        return run;
    }

    /** The aggregate ended at this skip and nothing came after it. */
    static boolean endsAt(ReviewState state, ChecksWait skipped) {
        return state.status() == ReviewState.Status.CANCELLED && skipped.head().equals(state.currentCommit())
                && state.round() == skipped.round();
    }

    /** No row reads as open, as the dashboard Re-run reads it. */
    private boolean pullRequestOpen(String reviewId) {
        return targets.forReview(reviewId).map(FixTargets.PushTarget::prState).map(OPEN::equals).orElse(true);
    }
}
