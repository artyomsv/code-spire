package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.DueRetries;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Dispatches review retries once their backoff has elapsed.
 *
 * <p>{@link ResultSaga} cannot wait for the delay itself — its consumer is {@code @Blocking} and ordered
 * per partition, so sleeping would stall every other review on that partition. It therefore records WHEN
 * the next attempt is due and returns; this sweeper turns a due row back into a {@code FetchDiff}, or, when the run
 * already sent its post, into that {@code PostComments} again.
 *
 * <p>Because the wait lives in the database rather than on a thread, a retry survives an orchestrator
 * restart, and {@link DueRetries#claim} clears the due time in the same statement that
 * reads it — so overlapping sweeps, or replicas, cannot dispatch one attempt twice.
 */
@ApplicationScoped
public class ReviewRetryScheduler {

    private static final Logger LOG = Logger.getLogger(ReviewRetryScheduler.class);

    @Inject
    ReviewProjection projection;

    @Inject
    WorkerCredentials workerCredentials;

    @Inject
    CommandsEmitter commands;

    /** Step 8b: an untrusted pull request's worker also reads its comments for link authors. */
    @Inject
    dev.codespire.orchestrator.factory.FixTargets targets;

    /**
     * The run's post, held until it is on the forge (V142). A run that reached its post is retried by posting again:
     * the review was already made and paid for, and a harness review's round never starts a second run, so a retry from
     * the diff waited for an answer that never came (stukans/monorepo PR 2036).
     */
    @Inject
    PostPendingStore posts;

    /** Whether the review still runs on the held post's commit: a closed or stopped review's post is never sent. */
    @Inject
    ReviewLifecycleService lifecycle;

    @Inject
    ReviewRoundLock rounds;

    @Inject
    DueRetries retries;

    /** Claimed retries that were neither sent nor put back, each with its round. A stop of the process loses them. */
    private final Map<String, Optional<Integer>> owed = new ConcurrentHashMap<>();

    /**
     * Every 5s: fine-grained enough for a 5s minimum backoff, and the query is a partial-index lookup on
     * "anything due?", which is empty almost always. {@code concurrentExecution = SKIP} keeps a slow
     * sweep from overlapping itself.
     */
    @Scheduled(every = "5s", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    void dispatchDueRetries() {
        Map.copyOf(owed).forEach(this::putBack);
        retries.claim(Instant.now()).forEach(this::dispatch);
    }

    /**
     * One claimed review. A failure here must not abandon the rest of the batch, and it must not leave the
     * review waiting on a retry that will never arrive: the claim already cleared {@code retry_at}, so the
     * run would sit in {@code reviewing} forever. Re-scheduling one tick later lets the next sweep try
     * again, bounded by the attempt budget the saga already applied. Under the round lock, so no Re-run or Continue starts
     * between the check of the round and the send.
     */
    private void dispatch(String reviewId, Integer round) {
        AtomicBoolean dispatched = new AtomicBoolean();
        try {
            rounds.holding(reviewId, () -> {
                if (isCurrent(reviewId, round)) send(reviewId, round);
                dispatched.set(true);
                return true;
            });
        } catch (RuntimeException e) {
            if (dispatched.get()) { // sent: a second one would run beside the first
                LOG.warnf(e, "The due retry for %s was dispatched, but its round lock did not end cleanly", reviewId);
                return;
            }
            LOG.warnf(e, "Could not dispatch the due retry for %s — re-scheduling for the next sweep", reviewId);
            putBack(reviewId, Optional.ofNullable(round));
        }
    }

    /** One that cannot be stored now is kept for the next sweep, and the claims beside it go on. */
    private void putBack(String reviewId, Optional<Integer> round) {
        try {
            retries.putBack(reviewId, round.orElse(null), Instant.now().plusSeconds(5));
            owed.remove(reviewId);
        } catch (RuntimeException e) {
            owed.put(reviewId, round);
            LOG.warnf(e, "The retry of %s could not be put back; the next sweep tries again", reviewId);
        }
    }

    /**
     * A later round has its own start, which may wait for the checks, and must not get the post of the round before
     * (artyomsv/code-spire#783).
     */
    private boolean isCurrent(String reviewId, Integer round) {
        if (retries.isCurrent(reviewId, round)) return true;
        LOG.debugf("Dropping the due retry of round %s of %s: another round took its place", round, reviewId);
        return false;
    }

    private void send(String reviewId, Integer round) {
        ReviewIds.Parsed parsed = ReviewIds.parse(reviewId);
        Optional<String> commit = projection.commitOf(reviewId);
        Optional<String> credential = workerCredentials.packForReview(reviewId);
        if (commit.isEmpty() || credential.isEmpty()) {
            // The provider was removed, or the row lost its commit: nothing to retry against. Leave
            // it alone — the operator can re-run, and inventing a dispatch here would fail anyway.
            LOG.warnf("Skipping due retry for %s — %s", reviewId,
                    commit.isEmpty() ? "no current commit on the review" : "no provider credential");
            return;
        }
        String head = commit.orElseThrow(() -> new IllegalStateException("No current commit on " + reviewId));
        String packed = credential.orElseThrow(
                () -> new IllegalStateException("No provider credential for " + reviewId));
        // A header from before rounds were stored: its result still names the round of now, or a late one ends the next.
        int run = round != null ? round : lifecycle.currentState(reviewId).round();
        retryFor(new Due(reviewId, parsed, head, packed, run)).ifPresent(retry -> {
            LOG.infof("Dispatching due retry for %s at commit %s as %s", reviewId, head,
                    retry.getClass().getSimpleName());
            commands.emit(retry);
        });
    }

    /** A claimed retry: the review, its current head, the credential packed for it now and the round its result names. */
    private record Due(String reviewId, ReviewIds.Parsed parsed, String head, String packed, int run) {
    }

    /**
     * What a due retry sends: a run that reached its post sends that post again, any other starts from the diff. Empty
     * when the held post's run has ended (a close, a merge or a stop): its post must never reach the forge, so it is
     * deleted. A FetchDiff retry was dropped by the saga's current-run guard; a held post goes to the worker, so it is
     * checked here.
     */
    private Optional<ActionCommand> retryFor(Due due) {
        Optional<ActionCommand.PostComments> held = projection.runTokenOf(due.reviewId())
                .flatMap(token -> posts.heldFor(due.reviewId(), due.head(), token));
        if (held.isPresent() && !reviewingOn(due.reviewId(), due.head())) {
            LOG.infof("Dropping due retry for %s: the review no longer runs on %s, so its post is not sent",
                    due.reviewId(), due.head());
            posts.done(due.reviewId());
            return Optional.empty();
        }
        return Optional.of(held.<ActionCommand>map(post -> post.withScmCredential(due.packed()))
                .orElseGet(() -> new ActionCommand.FetchDiff(due.reviewId(), due.parsed().repo(), due.parsed().prId(),
                        due.head(), due.packed(), targets.isUntrustedReview(due.reviewId()), due.run())));
    }

    /** The saga's current-run guard: the review is in progress, on this very commit. */
    private boolean reviewingOn(String reviewId, String commit) {
        ReviewState state = lifecycle.currentState(reviewId);
        return state.isReviewing() && commit.equals(state.currentCommit());
    }

    /** "8s" / "2m 30s", for the retry's note: read by an operator wondering why nothing is happening yet. */
    static String humanDelay(java.time.Duration delay) {
        long seconds = Math.max(0, delay.toSeconds());
        if (seconds < 60) {
            return seconds + "s";
        }
        long remainder = seconds % 60;
        return remainder == 0 ? (seconds / 60) + "m" : (seconds / 60) + "m " + remainder + "s";
    }
}
