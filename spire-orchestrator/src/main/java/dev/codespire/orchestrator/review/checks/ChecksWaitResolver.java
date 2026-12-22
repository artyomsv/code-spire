package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.event.IntegrationEvent.ChecksChanged;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.work.WorkReviewFixRows;
import dev.codespire.orchestrator.settings.AutomaticRestart;
import dev.codespire.orchestrator.settings.AutomaticRestartSettings;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Reads a waiting head's checks and acts on {@link ChecksWaitDecision}. Reached two ways: a {@code check_suite} or
 * {@code status} webhook for the head ({@link #wake}), and the fallback sweep ({@link #resume}), which also finishes an
 * outcome a process claimed and did not complete. The webhook only wakes; the read decides, so a forged or
 * out-of-order event cannot start or skip a review by itself.
 *
 * <p>A wait whose run is no longer the review's is dropped without a read: the aggregate no longer reviews that head
 * in that round (a close cancelled it, a newer commit or a re-run replaced it) or the review was archived.
 *
 * <p>A skipped run is read again the same two ways ({@link #reconsider}): a failed check that passes on a CI re-run of
 * the same commit reviews that head again ({@link SkippedRunRevival}), with no person in the loop.
 */
@ApplicationScoped
public class ChecksWaitResolver {

    private static final Logger LOG = Logger.getLogger(ChecksWaitResolver.class);

    @Inject
    ChecksWaitStore waits;

    @Inject
    ChecksReader reader;

    @Inject
    ChecksWaitOutcomes outcomes;

    @Inject
    ReviewLifecycleService lifecycle;

    @Inject
    ReviewProjection projection;

    /** Why a read failed, kept on the wait for the bell and the timeout's notice. */
    @Inject
    ChecksReadFailures readFailures;

    /** How far the checks are, for the Reviews list. */
    @Inject
    ChecksProgress progress;

    /** Whether the waited head conflicts with its base: what the lists show and what the factory repairs. */
    @Inject
    ChecksConflicts conflicts;

    /** The factory's repairs in progress. */
    @Inject
    WorkReviewFixRows repairs;

    /** Reviews a skipped head again when its checks turn green. */
    @Inject
    SkippedRunRevival revival;

    @Inject
    ChecksRecheckStore rechecks;

    /** Whether a skipped head is reviewed again at all (Settings → General). */
    @Inject
    AutomaticRestartSettings settings;

    /** A webhook said the checks on {@code event.headCommit()} changed; every review waiting on it reads them now. */
    public void wake(UUID repositoryId, ChecksChanged event) {
        // Both lists first: a wait this webhook skips must not be read again as a skipped row in the same wake.
        List<ChecksWait> waiting = waits.waitingOn(repositoryId, event.headCommit());
        List<ChecksWait> skipped = rechecks.skippedOn(repositoryId, event.headCommit());
        waiting.forEach(this::resolve);
        skipped.forEach(this::reconsider);
    }

    /** A row the sweep claimed: a wait to read, or a claimed outcome to finish. */
    public void resume(ChecksWait wait) {
        switch (wait.stage()) {
            case ADMITTED -> readyAdmitted(wait);
            case WAITING -> resolve(wait);
            // Fenced by the run's round under the round lock in dispatch: an earlier run's claim never starts a later one.
            case STARTING, STARTING_UNFINISHED -> outcomes.dispatch(wait);
            case SKIPPING -> outcomes.finishSkip(wait);
            case SKIPPED -> reconsider(wait);
            case REVIVING -> revival.resume(wait);
            case STARTED, TIMED_OUT, REVIVED -> LOG.debugf("review %s: run %d on %s is done", wait.reviewId(), wait.round(),
                    wait.head());
        }
    }

    public void resolve(ChecksWait wait) {
        if (!stillCurrent(wait)) {
            drop(wait);
            return;
        }
        ChecksVerdict verdict = reader.read(wait);
        readFailures.record(wait.run(), verdict.kind() == ChecksVerdict.Kind.UNREADABLE ? verdict.reason() : null);
        conflicts.record(wait.run(), verdict.merge());
        switch (actionOn(wait, verdict)) {
            case KEEP_WAITING -> keepWaiting(wait, verdict);
            case START -> outcomes.start(wait, verdict.asked());
            case START_UNFINISHED -> outcomes.startUnfinished(wait, verdict.missing(), verdict.asked());
            case SKIP -> {
                boolean skipped = outcomes.skip(wait, verdict.failed(), verdict.asked());
                if (skipped) progress.skipped(wait.run(), verdict.counts());
            }
        }
    }

    /**
     * A repair of the conflict pushes a new head, whose own run replaces this wait, so a review of this head would be
     * paid for nothing: it waits as long as the repair runs, past the timeout too.
     */
    private ChecksWaitDecision.Action actionOn(ChecksWait wait, ChecksVerdict verdict) {
        ChecksWaitDecision.Action action = ChecksWaitDecision.decide(wait, verdict, Instant.now());
        boolean starts = action == ChecksWaitDecision.Action.START || action == ChecksWaitDecision.Action.START_UNFINISHED;
        return starts && verdict.conflicting() && repairs.fixing(wait.reviewId())
                ? ChecksWaitDecision.Action.KEEP_WAITING : action;
    }

    /** A read that failed says nothing about the checks, so the last counts stay. */
    private void keepWaiting(ChecksWait wait, ChecksVerdict verdict) {
        LOG.debugf("review %s: checks on %s are %s", wait.reviewId(), wait.head(), verdict.kind());
        if (verdict.kind() != ChecksVerdict.Kind.UNREADABLE) progress.waiting(wait.run(), verdict.counts());
    }

    /**
     * A skipped run read again: green reviews its head in a new round; anything else leaves the skip standing. The
     * aggregate is asked first, so a review that moved on (a new commit, a Re-run, a revival) costs no forge read. With
     * the switch for
     * skipped reviews off, or the settings unreadable, the skip stands whoever asks, a webhook included.
     */
    public void reconsider(ChecksWait skipped) {
        if (settings.current().filter(AutomaticRestart::skipped).isEmpty()) return;
        if (!revival.stillSkipped(skipped)) return;
        ChecksVerdict verdict = reader.read(skipped);
        if (verdict.kind() != ChecksVerdict.Kind.GREEN || !verdict.pullRequestOpen()) {
            LOG.debugf("review %s: the skipped checks on %s are %s (open: %s)", skipped.reviewId(), skipped.head(),
                    verdict.kind(), verdict.pullRequestOpen());
            return;
        }
        revival.revive(skipped);
    }

    /**
     * An admitted run whose caller died before it began (its grace has passed: the sweep reads no younger one): made
     * readable with its header set up, in the one compare-and-set its caller would have made ({@link
     * ChecksWaitStore#ready}), so a recovery that comes second, or late, writes nothing. A caller that only ran late
     * finds
     * its own header write fenced (ReviewProjection).
     */
    private void readyAdmitted(ChecksWait wait) {
        if (!stillCurrent(wait)) {
            drop(wait);
            return;
        }
        if (waits.ready(wait.run())) {
            projection.touch(wait.reviewId());
        }
    }

    /** Drops the row only as it was read: a claim another resolver made since is its recovery intent and stays. */
    private void drop(ChecksWait wait) {
        waits.drop(wait);
        LOG.infof("review %s: dropped the wait on %s; the review no longer waits on that head", wait.reviewId(),
                wait.head());
    }

    private boolean stillCurrent(ChecksWait wait) {
        if (projection.archived(wait.reviewId())) return false;
        ReviewState state = lifecycle.currentState(wait.reviewId());
        return state.isReviewing() && wait.head().equals(state.currentCommit()) && state.round() == wait.round();
    }
}
