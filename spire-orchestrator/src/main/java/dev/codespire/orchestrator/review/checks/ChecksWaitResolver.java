package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.event.IntegrationEvent.ChecksChanged;
import dev.codespire.contract.event.IntegrationEvent.CloseReason;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.pipeline.FoundPullRequestCloses;
import dev.codespire.orchestrator.readmodel.ReviewProjection;

import dev.codespire.orchestrator.settings.AutomaticRestart;
import dev.codespire.orchestrator.settings.AutomaticRestartSettings;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads a waiting head's checks and acts on {@link ChecksWaitDecision}. Reached two ways: a {@code check_suite} or
 * {@code status} webhook for the head ({@link #wake}), and the fallback sweep ({@link #resume}), which also finishes an
 * outcome a process claimed and did not complete. The webhook only wakes; the read decides, so a forged or
 * out-of-order event cannot start or skip a review by itself.
 *
 * <p>A wait whose run is no longer the review's is dropped without a read: the aggregate no longer reviews that head
 * in that round (a close cancelled it, a newer commit or a re-run replaced it) or the review was archived. A read that
 * finds the pull request merged or closed sends the close that its webhook should have reported, starts nothing and
 * keeps the wait: the close cancels the run, and the next read drops the wait (artyomsv/code-spire#777).
 *
 * <p>A skipped run is read again the same two ways ({@link #reconsider}): a failed check that passes on a CI re-run of
 * the same commit reviews that head again ({@link SkippedRunRevival}), with no person in the loop.
 */
@ApplicationScoped
public class ChecksWaitResolver {

    private static final Logger LOG = Logger.getLogger(ChecksWaitResolver.class);
    static final String FOUND = "found while the review waited for its checks";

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


    /** Reviews a skipped head again when its checks turn green. */
    @Inject
    SkippedRunRevival revival;

    @Inject
    ChecksRecheckStore rechecks;

    /** Sends the close of a pull request that a read finds merged or closed. */
    @Inject
    FoundPullRequestCloses closes;

    /**
     * Each review's run whose pull request the last readable answer said had ended. Its close is on the way, so a later
     * read that fails must not start it on the timeout.
     */
    private final Map<String, ChecksWait.Run> ended = new ConcurrentHashMap<>();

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
        FoundPullRequestCloses.Asked asked = closes.before(wait.repositoryId(), wait.reviewId());
        Instant askedAt = Instant.now();
        ChecksVerdict verdict = reader.read(wait);
        Optional<CloseReason> end = endOf(verdict);
        if (end.isPresent()) {
            ended.put(wait.reviewId(), wait.run());
            closes.send(asked, end.orElseThrow(), FOUND);
            return;
        }
        if (verdict.kind() != ChecksVerdict.Kind.UNREADABLE) ended.remove(wait.reviewId());
        readFailures.record(wait.run(), verdict.kind() == ChecksVerdict.Kind.UNREADABLE ? verdict.reason() : null);
        conflicts.record(wait.run(), verdict.merge(), askedAt);
        switch (ChecksWaitDecision.decide(wait, verdict, Instant.now())) {
            case KEEP_WAITING -> keepWaiting(wait, verdict);
            case START -> start(wait, verdict);
            case START_UNFINISHED -> startUnfinished(wait, verdict);
            case SKIP -> {
                boolean skipped = outcomes.skip(wait, verdict.failed(), verdict.asked());
                if (skipped) progress.skipped(wait.run(), verdict.counts());
            }
        }
    }

    /** How the pull request ended, as the read says; a read that failed says nothing of it. */
    private static Optional<CloseReason> endOf(ChecksVerdict verdict) {
        return verdict.kind() == ChecksVerdict.Kind.UNREADABLE ? Optional.empty()
                : FoundPullRequestCloses.reasonOf(verdict.phase());
    }

    private void startUnfinished(ChecksWait wait, ChecksVerdict verdict) {
        if (wait.run().equals(ended.get(wait.reviewId()))) {
            keepWaiting(wait, verdict);
        } else {
            outcomes.startUnfinished(wait, verdict.missing(), verdict.asked());
        }
    }

    /**
     * A head without checks may have none because it conflicts, and GitHub works that out only once it is asked, so an
     * unknown answer is asked again before the start, for a short time.
     */
    private void start(ChecksWait wait, ChecksVerdict verdict) {
        if (verdict.kind() == ChecksVerdict.Kind.GREEN) {
            outcomes.start(wait, verdict.asked());
        } else if (verdict.merge() == null && conflicts.askAgainSoon(wait.run())) {
            keepWaiting(wait, verdict);
        } else {
            outcomes.startWithoutChecks(wait, verdict.asked());
        }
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
        ended.remove(wait.reviewId());
        LOG.infof("review %s: dropped the wait on %s; the review no longer waits on that head", wait.reviewId(),
                wait.head());
    }

    private boolean stillCurrent(ChecksWait wait) {
        if (projection.archived(wait.reviewId())) return false;
        ReviewState state = lifecycle.currentState(wait.reviewId());
        return state.isReviewing() && wait.head().equals(state.currentCommit()) && state.round() == wait.round();
    }
}
