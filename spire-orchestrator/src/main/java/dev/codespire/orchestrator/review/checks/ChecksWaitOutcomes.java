package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.port.PullRequestLander.CheckScope;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.pipeline.CommandsEmitter;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.repository.RepositoryRegistry;
import dev.codespire.orchestrator.repository.StartReview;
import dev.codespire.orchestrator.review.checks.ChecksWait.Stage;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.orchestrator.work.ConflictRepairHold;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.List;
import java.util.Optional;

/**
 * What ends a wait for checks: the review starts (green, no checks, or the timeout) or is skipped (red).
 *
 * <p>Each outcome first claims the waiting run ({@link ChecksWaitStore#claim}); only the claimant acts, so two
 * resolvers (a webhook and the sweep, two webhooks) never both start, never both skip, and a skip never cancels a run
 * another resolver started. The claimed row is the recoverable intent: the effects follow, and the row is completed
 * last, so a process that dies in between leaves the claim for the sweep, which finishes it ({@link #dispatch},
 * {@link #finishSkip}). A restart can therefore send a run's FetchDiff twice, never zero times; the stale-run
 * guard and the worker's claims make that idempotent downstream. A skip shows as "Skipped: checks failed" with the
 * failed checks' names; with Verdict labels on, the call that ends its run also sends one {@code LabelChecksFailed},
 * and a recovered skip that finds its run already ended sends none (the worker's per-run receipt guards the rest).
 */
@ApplicationScoped
public class ChecksWaitOutcomes {

    private static final Logger LOG = Logger.getLogger(ChecksWaitOutcomes.class);
    private static final String NO_NAMES = "a check";

    @Inject
    ChecksWaitStore waits;

    @Inject
    ReviewLifecycleService lifecycle;

    @Inject
    ReviewProjection projection;

    @Inject
    CommandsEmitter commands;

    @Inject
    WorkerCredentials credentials;

    @Inject
    ReviewRoundLock rounds;

    /** The repository's "Verdict labels" (V120) and "Start review" (V121), read when a skip ends its run. */
    @Inject
    RepositoryRegistry repositories;

    @Inject
    StartReviewSetting setting;

    /** No review starts on a head whose conflict the factory repairs now. */
    @Inject
    ConflictRepairHold repairs;

    @Inject
    ChecksConflicts conflicts;

    /** How {@link #endRun} found the claimed run: ended by this call, ended before (a recovered skip), or not current. */
    private enum RunEnd { ENDED_NOW, ENDED_BEFORE, NOT_CURRENT }

    /** Every check finished green, or the head has none: the review starts as it would have at once. */
    public void start(ChecksWait wait) {
        start(wait, null);
    }

    /** {@link #start(ChecksWait)} for a read made in {@code asked}: claimed only while the repository still waits so. */
    public void start(ChecksWait wait, CheckScope asked) {
        claimThenDispatch(wait.at(Stage.STARTING), asked);
    }

    /** The head has no checks: as {@link #start}, unless a conflict just found explains why there are none. */
    public void startWithoutChecks(ChecksWait wait, CheckScope asked) {
        startUnlessConflictFound(wait.at(Stage.STARTING), asked);
    }

    /**
     * Checks still pending after the timeout: the review starts, and the kept row keeps it from approving. {@code missing}
     * names the required checks that never reported, kept with the claim for the start's notice.
     */
    public void startUnfinished(ChecksWait wait, List<String> missing, CheckScope asked) {
        startUnlessConflictFound(wait.unfinished(missing), asked);
    }

    /**
     * A check failed: no review runs and nothing is charged. True only for the read that skipped the run, so a slower
     * reader whose claim came second stores nothing of its own.
     */
    public boolean skip(ChecksWait wait, List<String> failed, CheckScope asked) {
        ChecksWait claimed = wait.skipping(failed.isEmpty() ? NO_NAMES : String.join(", ", failed));
        if (!waits.claim(claimed, asked)) return false;
        finishSkip(claimed);
        return true;
    }

    /**
     * Sends a claimed start's FetchDiff, then completes the claim, under the review's round lock and only while the
     * claimed run is still the review's current run: a re-run of the same head (admitted under the same lock) or a newer
     * commit is never sent an earlier run's start, and the stale claim is dropped. A failed send leaves the claim for
     * the sweep; it is never restored to a waiting row, which could replace a newer run's wait.
     */
    public void dispatch(ChecksWait claimed) {
        Optional<String> credential = credentialFor(claimed);
        if (credential.isEmpty()) return;
        if (!rounds.holding(claimed.reviewId(), () -> sendIfCurrent(claimed, credential.orElseThrow()))) return;
        StartNote note = StartNote.of(claimed);
        projection.updateStatus(claimed.reviewId(), "reviewing", ReviewProjection.STAGE_DIFF);
        projection.appendEvent(claimed.reviewId(), "integration", note.type(), note.detail());
        // Never the detail: it names checks as the forge spelled them, and a log line must not echo forge text.
        LOG.infof("review %s: %s on %s; the review starts", claimed.reviewId(), note.type(), claimed.head());
    }

    /**
     * Ends a claimed skip's run and notes it, then completes the claim. The run is ended under the review's
     * round lock and only while its round is still the review's: a re-run on the same head (which takes the same lock)
     * or a newer commit is never cancelled, and this claim is dropped instead.
     */
    public void finishSkip(ChecksWait claimed) {
        if (!rounds.holding(claimed.reviewId(), () -> endRunAndMark(claimed))) {
            waits.drop(claimed);
            return;
        }
        waits.finish(claimed);
    }

    /** Under the round lock: the run's end, its note and its label, so a re-run admitted next is never cancelled. */
    private boolean endRunAndMark(ChecksWait claimed) {
        RunEnd end = endRun(claimed);
        if (end == RunEnd.NOT_CURRENT) return false;
        String names = claimed.failedChecks() == null ? NO_NAMES : claimed.failedChecks();
        projection.setNote(claimed.reviewId(), "Checks failed on " + claimed.head() + ": " + names
                + ". No review ran and nothing was charged. If a re-run of these checks passes, the review starts"
                + " again: on the check's webhook, or on a read every 15 minutes for 24 hours. A new commit waits for"
                + " its own checks.");
        projection.appendEvent(claimed.reviewId(), "integration", "ChecksFailed",
                "failed on " + claimed.head() + ": " + names);
        LOG.infof("review %s: checks failed on %s (%s); the review is skipped", claimed.reviewId(), claimed.head(), names);
        if (end == RunEnd.ENDED_NOW) labelIfAsked(claimed);
        return true;
    }

    /** This run's end, which a restart may find already appended; NOT_CURRENT when a newer run is the review's. */
    private RunEnd endRun(ChecksWait claimed) {
        ReviewState state = lifecycle.currentState(claimed.reviewId());
        if (state.round() != claimed.round()) return RunEnd.NOT_CURRENT;
        boolean ended = !lifecycle.handle(claimed.reviewId(), new RecordCommand.SkipReview(claimed.head(),
                claimed.round(), ChecksWaitStatus.CHECKS_FAILED)).isEmpty();
        if (ended) return RunEnd.ENDED_NOW;
        // Only this skip's own cancel: an operator's stop that came first is not a skip, and a skipped row would let a
        // green re-run of the checks restart the stopped review.
        boolean endedBefore = state.status() == ReviewState.Status.CANCELLED && claimed.head().equals(state.currentCommit())
                && ChecksWaitStatus.CHECKS_FAILED.equals(state.cancelReason());
        return endedBefore ? RunEnd.ENDED_BEFORE : RunEnd.NOT_CURRENT;
    }

    /**
     * With Verdict labels on and Start review still "After checks finish" (it may have changed while the run waited),
     * asks the worker to label the skipped head {@code review: ci-failed}; it writes only while the pull request's head
     * is still that commit, once per run. Skips exist only on a forge with a check read (GitHub), the same forge verdict
     * labels are offered on.
     */
    private void labelIfAsked(ChecksWait claimed) {
        if (setting.of(claimed.repositoryId()) != StartReview.AFTER_CHECKS) return;
        if (!repositories.verdictLabels(claimed.repositoryId()).orElse(false)) return;
        ReviewIds.Parsed review = ReviewIds.parse(claimed.reviewId());
        credentialFor(claimed).ifPresent(credential -> commands.emit(new ActionCommand.LabelChecksFailed(
                claimed.reviewId(), review.repo(), review.prId(), claimed.head(), claimed.round(), credential)));
    }

    /** Under the round lock: the start is sent only to the run the claim was made for. */
    private boolean sendIfCurrent(ChecksWait claimed, String credential) {
        ReviewState state = lifecycle.currentState(claimed.reviewId());
        if (!state.isReviewing() || !claimed.head().equals(state.currentCommit()) || state.round() != claimed.round()) {
            waits.drop(claimed);
            LOG.infof("review %s: no start for round %d on %s; a newer run is the review's", claimed.reviewId(),
                    claimed.round(), claimed.head());
            return false;
        }
        ReviewIds.Parsed review = ReviewIds.parse(claimed.reviewId());
        commands.emit(new ActionCommand.FetchDiff(claimed.reviewId(), review.repo(), review.prId(), claimed.head(),
                credential, claimed.untrusted(), claimed.round()));
        waits.finish(claimed);
        return true;
    }

    private Optional<String> credentialFor(ChecksWait wait) {
        Optional<String> credential = credentials.packForReview(wait.reviewId());
        if (credential.isEmpty()) {
            LOG.warnf("review %s: no usable reviewer account, so the wait on %s cannot end; select an enabled Reviewer"
                    + " under Settings -> Repositories", wait.reviewId(), wait.head());
        }
        return credential;
    }

    private void claimThenDispatch(ChecksWait claimed, CheckScope asked) {
        if (repairs.unlessRepairing(claimed.reviewId(), claimed.head(), () -> waits.claim(claimed, asked))) dispatch(claimed);
    }

    /**
     * A start that is not green. A conflict just found gives the factory one chance to repair it first; it is asked for
     * in the claim's own transaction, so another read that finds one now is seen, or finds the wait claimed.
     */
    private void startUnlessConflictFound(ChecksWait claimed, CheckScope asked) {
        if (repairs.unlessRepairing(claimed.reviewId(), claimed.head(),
                () -> !conflicts.holdsStart(claimed.run()) && waits.claim(claimed, asked))) dispatch(claimed);
    }

    /**
     * The history line of a start: why the review started. A start on the timeout names the required checks that never
     * reported, and never says the checks finished (artyomsv/code-spire#627).
     */
    private record StartNote(String type, String detail) {
        static StartNote of(ChecksWait claimed) {
            if (claimed.stage() == Stage.STARTING_UNFINISHED) {
                return new StartNote("ChecksTimedOut", "checks on " + claimed.head() + " still pending after "
                        + ChecksWaitDecision.TIMEOUT.toMinutes() + " minutes" + neverReported(claimed.failedChecks())
                        + "; the review starts and will not approve");
            }
            return new StartNote("ChecksPassed", "checks finished on " + claimed.head() + "; the review starts");
        }

        /** The claim's names, one per line ({@link ChecksWait#unfinished}), each quoted: a name may hold a comma. */
        private static String neverReported(String names) {
            if (names == null || names.isBlank()) return "";
            List<String> each = names.lines().filter(name -> !name.isBlank()).toList();
            return "; " + each.size() + (each.size() == 1 ? " required check never reported: "
                    : " required checks never reported: ")
                    + String.join(", ", each.stream().map(name -> "\"" + name + "\"").toList());
        }
    }
}
