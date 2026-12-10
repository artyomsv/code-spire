package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.command.ActionCommand.FetchDiff;
import dev.codespire.contract.command.RecordCommand.ReviveReview;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.orchestrator.factory.FixTargets;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.pipeline.PullRequestAuthors;
import dev.codespire.orchestrator.policy.ReviewPolicy;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.checks.ChecksWait.Stage;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Reviews a skipped head again once its checks read green on an open pull request: a CI job that failed and passed on
 * a re-run of the same commit (spired.dev, PR 530: a CodeQL job lost the Gradle plugin portal, passed on its re-run,
 * and the review stayed "Skipped: checks failed" until a person clicked Re-run). ADR-047, amended 2026-12-10.
 *
 * <p>The skipped row is first claimed {@code reviving} ({@link ChecksRecheckStore#claimRevival}): one resolver wins,
 * and the claim is the recoverable intent. Under the review's round lock the revival then checks every gate an
 * automatic review passes (not archived, not Observe mode, the pull request open on the review row, its author
 * admitted by the selected reviewer's allowlist), clears the worker's claims for that head, and asks the aggregate for
 * {@link ReviveReview}, which accepts only while the run that ended last is this very skip. The new round follows the
 * repository's current Start review setting: under "After checks finish" it waits for its checks and replaces the
 * row; under "Immediately" it starts at once and the row ends {@code revived}.
 *
 * <p>A process that dies after the aggregate accepted the round leaves the row {@code reviving}; the sweep resumes it,
 * finds the round accepted on the same head, and records its wait or sends its start. A refusal, or a review that
 * moved on, puts the row back to {@code skipped}.
 */
@ApplicationScoped
public class SkippedRunRevival {

    private static final Logger LOG = Logger.getLogger(SkippedRunRevival.class);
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

    @Inject
    ReviewPolicy policy;

    @Inject
    PullRequestAuthors authors;

    @Inject
    ChecksRecheckStore rechecks;

    @Inject
    RevivedHeadClaims claims;

    @Inject
    RevivalHeader header;

    /** Whether the review still ends at this skip, read without the forge: what decides if a check read is worth it. */
    public boolean stillSkipped(ChecksWait skipped) {
        return endsAt(lifecycle.currentState(skipped.reviewId()), skipped) && !projection.archived(skipped.reviewId());
    }

    /** The skipped head read green on an open pull request: claim the revival, then make it. */
    public void revive(ChecksWait skipped) {
        if (!rechecks.claimRevival(skipped)) return;
        resume(skipped.at(Stage.REVIVING));
    }

    /** Makes a claimed revival, or finishes one a process left; the sweep calls it for a {@code reviving} row. */
    public void resume(ChecksWait reviving) {
        String reviewId = reviving.reviewId();
        Optional<String> credential = credentials.packForReview(reviewId);
        if (credential.isEmpty()) {
            LOG.warnf("review %s: the checks on %s passed, but no usable reviewer account can review it; select an"
                    + " enabled Reviewer under Settings -> Repositories", reviewId, reviving.head());
            rechecks.restoreSkipped(reviving);
            return;
        }
        String fetchCredential = credential.orElseThrow();
        rounds.holding(reviewId, () -> decide(reviving, fetchCredential))
                .ifPresent(run -> started(reviving, fetchCredential, run));
    }

    /** After the lock: a waiting round is made readable (round-fenced in the store), and the start is recorded. */
    private void started(ChecksWait reviving, String credential, ReviewStartGate.AcceptedRun run) {
        String reviewId = reviving.reviewId();
        if (run.waits()) gate.begin(fetch(reviving, credential), run);
        projection.appendEvent(reviewId, "integration", "ChecksPassedAfterSkip",
                "checks passed on " + reviving.head() + " after a re-run; round " + run.round() + " starts");
        LOG.infof("review %s: the checks on %s passed after a skip; round %d reviews it", reviewId, reviving.head(),
                run.round());
    }

    /** Under the round lock, so an archive, a Re-run or a push admitted first is never followed by this round. */
    private Optional<ReviewStartGate.AcceptedRun> decide(ChecksWait reviving, String credential) {
        ReviewState state = lifecycle.currentState(reviving.reviewId());
        if (endsAt(state, reviving)) return admit(reviving, credential);
        if (admittedFor(state, reviving)) return recover(reviving, credential, state.round());
        rechecks.restoreSkipped(reviving);
        return Optional.empty();
    }

    /**
     * Fixes how the round starts and records it on the claim before the aggregate is asked, so a recovery never reads
     * the setting again; then admits it in that mode.
     */
    private Optional<ReviewStartGate.AcceptedRun> admit(ChecksWait reviving, String credential) {
        String reviewId = reviving.reviewId();
        Optional<String> refusal = refusal(reviewId);
        if (refusal.isPresent()) {
            LOG.infof("review %s: the checks on %s passed, but it is not reviewed again: %s", reviewId,
                    reviving.head(), refusal.orElseThrow());
            rechecks.restoreSkipped(reviving);
            return Optional.empty();
        }
        claims.clear(reviewId, reviving.head());
        Optional<UUID> waitingIn = gate.waitingRepository(reviewId);
        rechecks.recordStartMode(reviving, waitingIn.isPresent());
        Optional<ReviewStartGate.AcceptedRun> run = waitingIn.isPresent()
                ? gate.admitWaiting(admission(reviving), waitingIn.orElseThrow())
                : gate.startsAtOnce(admission(reviving));
        if (run.isEmpty()) {
            rechecks.restoreSkipped(reviving);
            return run;
        }
        header.start(reviewId, reviving.head(), run.orElseThrow().round());
        return sentIfCurrent(reviving, credential, run.orElseThrow());
    }

    /**
     * The aggregate accepted this revival's round, but its wait or its start was never recorded. It is finished in the
     * start mode fixed at admission, never the setting now: a waiting round is recorded through the gate (a declined
     * admission of the same request records the accepted, unrecorded run); one that starts at once is sent its start,
     * which the stale-run guard and the worker's claims keep from running twice.
     */
    private Optional<ReviewStartGate.AcceptedRun> recover(ChecksWait reviving, String credential, int round) {
        Optional<Boolean> waits = rechecks.startModeOf(reviving);
        if (waits.isEmpty()) {
            rechecks.restoreSkipped(reviving);
            return Optional.empty();
        }
        header.start(reviving.reviewId(), reviving.head(), round);
        if (!waits.orElseThrow()) return sentIfCurrent(reviving, credential, new ReviewStartGate.AcceptedRun(round, false));
        gate.admitWaiting(admission(reviving), reviving.repositoryId());
        LOG.infof("review %s: recovered the wait of round %d, revived on %s", reviving.reviewId(), round,
                reviving.head());
        return Optional.empty();
    }

    /**
     * Under the round lock: a round that starts at once is sent only while it is still the review's current run, as
     * ChecksWaitOutcomes.sendIfCurrent does, so a push or a Re-run admitted since is never sent this round's start. The
     * revival is complete either way. A waiting round is made readable after the lock.
     */
    private Optional<ReviewStartGate.AcceptedRun> sentIfCurrent(ChecksWait reviving, String credential,
                                                                 ReviewStartGate.AcceptedRun run) {
        if (run.waits()) return Optional.of(run);
        ReviewState state = lifecycle.currentState(reviving.reviewId());
        boolean current = state.isReviewing() && reviving.head().equals(state.currentCommit())
                && state.round() == run.round();
        if (current) gate.begin(fetch(reviving, credential), run);
        rechecks.finishRevival(reviving);
        return current ? Optional.of(run) : Optional.empty();
    }

    private static FetchDiff fetch(ChecksWait reviving, String credential) {
        ReviewIds.Parsed review = ReviewIds.parse(reviving.reviewId());
        return new FetchDiff(reviving.reviewId(), review.repo(), review.prId(), reviving.head(), credential,
                reviving.untrusted());
    }

    /** Why an automatic review of this pull request may not start now, or empty when it may. */
    private Optional<String> refusal(String reviewId) {
        if (projection.archived(reviewId)) return Optional.of("the review is archived");
        if (policy.observeOnly()) return Optional.of("the deployment is in Observe mode");
        if (!pullRequestOpen(reviewId)) return Optional.of("the pull request is not open");
        if (!authors.admitsStoredAuthor(reviewId)) return Optional.of("its author is not in the reviewer's allowlist");
        return Optional.empty();
    }

    private static ReviewStartGate.Admission admission(ChecksWait reviving) {
        return new ReviewStartGate.Admission(reviving.reviewId(), new ReviveReview(reviving.head(), reviving.round(),
                ChecksWaitStatus.CHECKS_FAILED), reviving.untrusted());
    }

    /** The aggregate ended at this skip and nothing came after it: the decider's own condition, read early. */
    static boolean endsAt(ReviewState state, ChecksWait skipped) {
        return state.status() == ReviewState.Status.CANCELLED
                && ChecksWaitStatus.CHECKS_FAILED.equals(state.cancelReason())
                && skipped.head().equals(state.currentCommit()) && state.round() == skipped.round();
    }

    /**
     * The round right after this skip runs on the same head and was started by a revival: this one's, accepted before a
     * crash. A dashboard Re-run on the same head has the same round and head but its own trigger, and is never taken.
     */
    private static boolean admittedFor(ReviewState state, ChecksWait reviving) {
        return state.isReviewing() && Objects.equals(reviving.head(), state.currentCommit())
                && state.round() == reviving.round() + 1 && ReviveReview.TRIGGER.equals(state.runTrigger());
    }

    /** No row reads as open, as the dashboard Re-run reads it. */
    private boolean pullRequestOpen(String reviewId) {
        return targets.forReview(reviewId).map(FixTargets.PushTarget::prState).map(OPEN::equals).orElse(true);
    }
}
