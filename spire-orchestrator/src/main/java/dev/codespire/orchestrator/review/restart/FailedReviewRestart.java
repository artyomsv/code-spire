package dev.codespire.orchestrator.review.restart;

import dev.codespire.contract.command.ActionCommand.FetchDiff;
import dev.codespire.contract.command.RecordCommand.RestartReview;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.orchestrator.factory.FixTargets;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.checks.AutomaticReviewGate;
import dev.codespire.orchestrator.review.checks.ReviewStartGate;
import dev.codespire.orchestrator.review.checks.RevivalHeader;
import dev.codespire.orchestrator.review.checks.RevivedHeadClaims;
import dev.codespire.orchestrator.review.restart.ReviewRestart.EndReason;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.time.Clock;
import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Starts a claimed restart of a failed review, or finishes one a process left
 * (docs/superpowers/specs/2026-12-12-automatic-review-restart-design.md §6). It works as the skipped revival does
 * ({@code SkippedRunRevival}): under the review's round lock it checks that the review still ends at that very failure
 * and passes the gates of an automatic review, clears the worker's claims for the head, fixes how the round starts, and
 * asks the aggregate for {@link RestartReview}, which accepts only while the failure stands.
 *
 * <p>A refusal that can change puts the restart off by one interval without using it up; a lasting one, or a review that
 * moved on, ends the series.
 */
@ApplicationScoped
public class FailedReviewRestart {

    private static final Logger LOG = Logger.getLogger(FailedReviewRestart.class);

    @Inject
    ReviewRestartStore store;

    @Inject
    ReviewProjection projection;

    @Inject
    ReviewLifecycleService lifecycle;

    @Inject
    ReviewRoundLock rounds;

    @Inject
    ReviewStartGate starts;

    @Inject
    AutomaticReviewGate gate;

    @Inject
    WorkerCredentials credentials;

    /** Whether the pull request is a fork's, as its review's start sends it. */
    @Inject
    FixTargets targets;

    @Inject
    RevivedHeadClaims claims;

    @Inject
    RevivalHeader header;

    Clock clock = Clock.systemUTC();

    /** A claimed restart and the settings it is handled under. */
    private record Claim(ReviewRestart restart, AutomaticRestart values) {
        String reviewId() {
            return restart.reviewId();
        }
    }

    /** The round a claim makes: the accepted run, and the account its start is sent with. */
    private record Start(ReviewStartGate.AcceptedRun run, String credential) {
    }

    /**
     * {@code values}: the settings now. A round the aggregate already accepted is finished whatever they say; a new one
     * is asked for only while the switch for failed reviews is on.
     */
    public void resume(ReviewRestart starting, AutomaticRestart values) {
        Claim claim = new Claim(starting, values);
        rounds.holding(claim.reviewId(), () -> decide(claim, Settings.AVAILABLE)).ifPresent(start -> started(claim, start));
    }

    /**
     * The settings cannot be read: an accepted round is still finished, and nothing new is asked for. The defaults only
     * word what is written about the accepted round.
     */
    public void resumeWithoutSettings(ReviewRestart starting) {
        Claim claim = new Claim(starting, AutomaticRestart.DEFAULT);
        rounds.holding(claim.reviewId(), () -> decide(claim, Settings.UNAVAILABLE)).ifPresent(start -> started(claim, start));
    }

    /** After the lock: a waiting round is made readable (round-fenced in the store), and the start is recorded. */
    private void started(Claim claim, Start start) {
        ReviewRestart restart = claim.restart();
        if (start.run().waits()) starts.begin(fetch(restart, start.credential()), start.run());
        projection.appendEvent(claim.reviewId(), "integration", "ReviewRestarted", "restart " + restart.number() + " of "
                + claim.values().maximum() + " after round " + restart.round() + " failed; round " + start.run().round()
                + " starts");
        LOG.infof("review %s: round %d failed; round %d reviews %s again", claim.reviewId(), restart.round(),
                start.run().round(), restart.head());
    }

    private enum Settings { AVAILABLE, UNAVAILABLE }

    /** Under the round lock, so a Re-run, an archive, a stop or a push admitted first is never followed by this round. */
    private Optional<Start> decide(Claim claim, Settings settings) {
        // A slow member of a sweep batch may reach this lock after another sweep reclaimed its lease.
        // Only the current claimant may recover an accepted round or send its first command.
        if (store.find(claim.reviewId()).filter(claim.restart()::equals).isEmpty()) return Optional.empty();
        ReviewState state = lifecycle.currentState(claim.reviewId());
        ReviewRestart restart = claim.restart();
        // Scheduling precedes recording the failure. A delayed delivery may still settle this round.
        boolean settling = state.isReviewing() && state.round() == restart.round()
                && Objects.equals(state.currentCommit(), restart.head());
        if (!settling && !endsAt(state, restart)) return finishAccepted(claim, state);
        if (settings == Settings.AVAILABLE) {
            if (!claim.values().failed()) return end(claim, EndReason.SWITCHED_OFF);
            return settling ? putOff(claim, "the failed round is still settling") : permitted(claim);
        }
        LOG.warnf("review %s: its restart waits: the Automatic restart settings cannot be read", claim.reviewId());
        return Optional.empty(); // still claimed, so it is looked at again after its lease
    }

    /** The review no longer ends at the failure: this restart's own round was accepted, or the review moved on. */
    private Optional<Start> finishAccepted(Claim claim, ReviewState state) {
        if (!admittedFor(state, claim.restart())) {
            store.end(claim.restart(), EndReason.MOVED_ON);
            return Optional.empty();
        }
        // Accepted before a crash: without an account the claim stays, and the sweep finishes it once there is one.
        return credentials.packForReview(claim.reviewId()).flatMap(packed -> recover(claim,
                new Start(new ReviewStartGate.AcceptedRun(state.round(), false), packed)));
    }

    /** No round was accepted for this claim (a first start, or a crash before that): the switch rules. */
    private Optional<Start> permitted(Claim claim) {
        return credentials.packForReview(claim.reviewId()).map(credential -> admit(claim, credential))
                .orElseGet(() -> putOff(claim, "no usable reviewer account can review it"));
    }

    private Optional<Start> admit(Claim claim, String credential) {
        ReviewRestart restart = claim.restart();
        // One interval of grace: a restart due at the very end of its window is swept a little later.
        Optional<EndReason> over = ReviewRestarts.over(restart, Instant.now(clock).minus(claim.values().interval()),
                claim.values());
        if (over.isPresent()) return end(claim, over.orElseThrow());
        Optional<AutomaticReviewGate.Refusal> refusal = gate.refusal(claim.reviewId());
        if (refusal.isPresent()) {
            return refusal.orElseThrow().lasting() ? end(claim, EndReason.MOVED_ON)
                    : putOff(claim, refusal.orElseThrow().reason());
        }
        claims.clear(claim.reviewId(), restart.head());
        Optional<UUID> waitingIn = starts.waitingRepository(claim.reviewId());
        store.recordStartMode(restart, waitingIn.isPresent());
        Optional<ReviewStartGate.AcceptedRun> run = waitingIn.isPresent()
                ? starts.admitWaiting(admission(restart), waitingIn.orElseThrow()) : starts.startsAtOnce(admission(restart));
        if (run.isEmpty()) return end(claim, EndReason.MOVED_ON);
        writeHeader(claim, run.orElseThrow().round());
        return sent(restart, new Start(run.orElseThrow(), credential));
    }

    /**
     * The aggregate accepted this restart's round, but its wait or its start was never recorded. It is finished in the
     * start mode fixed at admission, never the repository's setting now.
     */
    private Optional<Start> recover(Claim claim, Start accepted) {
        ReviewRestart restart = claim.restart();
        writeHeader(claim, accepted.run().round());
        if (!store.startModeOf(restart).orElse(false)) return sent(restart, accepted);
        projection.repositoryIdOf(claim.reviewId())
                .ifPresent(repository -> starts.admitWaiting(admission(restart), repository));
        store.finish(restart);
        LOG.infof("review %s: recovered the wait of round %d, restarted on %s", claim.reviewId(), accepted.run().round(),
                restart.head());
        return Optional.empty();
    }

    /**
     * Under the round lock: a round that starts at once is sent only while it is still the review's current run, so a
     * push admitted since is never sent this round's start. A waiting round is made readable after the lock. Either way
     * the restart is complete.
     */
    private Optional<Start> sent(ReviewRestart restart, Start start) {
        ReviewState state = lifecycle.currentState(restart.reviewId());
        boolean current = state.isReviewing() && state.round() == start.run().round();
        if (current && !start.run().waits()) starts.begin(fetch(restart, start.credential()), start.run());
        store.finish(restart);
        return current ? Optional.of(start) : Optional.empty();
    }

    private void writeHeader(Claim claim, int round) {
        ReviewRestart restart = claim.restart();
        header.start(new RevivalHeader.Round(claim.reviewId(), restart.head(), round), "Round " + restart.round()
                + " failed; automatic restart " + restart.number() + " of " + claim.values().maximum() + ".");
    }

    /** Checked again one interval later, while that is inside the window; the restart is not used up. */
    private Optional<Start> putOff(Claim claim, String reason) {
        Instant again = Instant.now(clock).plus(claim.values().interval());
        Optional<EndReason> over = ReviewRestarts.over(claim.restart(), again, claim.values());
        if (over.isPresent()) return end(claim, over.orElseThrow());
        LOG.infof("review %s: its restart is put off: %s", claim.reviewId(), reason);
        store.putOff(claim.restart(), claim.values().interval());
        projection.touch(claim.reviewId());
        return Optional.empty();
    }

    private Optional<Start> end(Claim claim, EndReason reason) {
        LOG.infof("review %s: round %d is not restarted (%s)", claim.reviewId(), claim.restart().round(), reason);
        if (store.end(claim.restart(), reason)) projection.touch(claim.reviewId());
        return Optional.empty();
    }

    private ReviewStartGate.Admission admission(ReviewRestart restart) {
        return new ReviewStartGate.Admission(restart.reviewId(), new RestartReview(restart.head(), restart.round()),
                targets.isUntrustedReview(restart.reviewId()));
    }

    private FetchDiff fetch(ReviewRestart restart, String credential) {
        ReviewIds.Parsed review = ReviewIds.parse(restart.reviewId());
        return new FetchDiff(restart.reviewId(), review.repo(), review.prId(), restart.head(), credential,
                targets.isUntrustedReview(restart.reviewId()));
    }

    /** The aggregate ended at this failure and nothing came after it: the decider's own condition, read early. */
    private static boolean endsAt(ReviewState state, ReviewRestart restart) {
        return state.status() == ReviewState.Status.FAILED && !"post-comments".equals(state.failurePhase())
                && Objects.equals(restart.head(), state.currentCommit())
                && state.round() == restart.round();
    }

    /** The round right after this failure, started by a restart: this one's, accepted before a crash. */
    private static boolean admittedFor(ReviewState state, ReviewRestart restart) {
        return state.isReviewing() && Objects.equals(restart.head(), state.currentCommit())
                && state.round() == restart.round() + 1 && RestartReview.TRIGGER.equals(state.runTrigger());
    }
}
