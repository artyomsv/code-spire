package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.readmodel.ReviewProjection.RetryClaim;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import java.util.Optional;
import java.util.Set;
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
 * restart, and {@link ReviewProjection#claimRuns} leases a post or clears a pre-post retry in the statement that
 * reads it — so overlapping sweeps, or replicas, cannot dispatch one attempt twice.
 */
@ApplicationScoped
public class ReviewRetryScheduler {

    java.time.Clock clock = java.time.Clock.systemUTC();

    private static final Logger LOG = Logger.getLogger(ReviewRetryScheduler.class);

    private final Set<RetryClaim> owed = ConcurrentHashMap.newKeySet();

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

    /**
     * Every 5s: fine-grained enough for a 5s minimum backoff, and the query is a partial-index lookup on
     * "anything due?", which is empty almost always. {@code concurrentExecution = SKIP} keeps a slow
     * sweep from overlapping itself.
     */
    @Scheduled(every = "5s", concurrentExecution = Scheduled.ConcurrentExecution.SKIP,
            skipExecutionIf = Scheduled.ApplicationNotRunning.class)
    void dispatchDueRetries() {
        Set.copyOf(owed).forEach(this::putBack);
        for (RetryClaim due : projection.claimRuns(clock.instant())) {
            AtomicBoolean finished = new AtomicBoolean();
            try {
                posts.underLock(due.reviewId(), () -> {
                    dispatch(due);
                    finished.set(true);
                });
            } catch (RuntimeException failure) {
                if (finished.get()) {
                    LOG.warnf(failure, "Round lock failed to end after dispatch for %s", due.reviewId());
                } else {
                    LOG.warnf(failure, "Deferring retry for %s after a dispatch failure", due.reviewId());
                    putBack(due);
                }
            }
        }
    }

    private void putBack(RetryClaim due) {
        try {
            projection.rescheduleRetry(due, clock.instant().plusSeconds(5));
            owed.remove(due);
        } catch (RuntimeException unavailable) {
            owed.add(due);
            LOG.errorf(unavailable, "Could not restore retry for %s", due.reviewId());
        }
    }

    private void dispatch(RetryClaim due) {
        String id = due.reviewId();
        PostRun run = new PostRun(id, due.commit(), due.token());
        if (!posts.current(due)) return;
        ReviewState state = lifecycle.currentState(id);
        if (!state.isReviewing() || !due.commit().equals(state.currentCommit())) {
            if (due.postState() != null && state.status() != ReviewState.Status.FAILED) {
                posts.discard(run);
            }
            return;
        }
        if (due.round() > 0 && due.round() != state.round()) return;
        if (due.postState() != null) {
            post(run, due.revision());
            return;
        }
        ReviewIds.Parsed parsed = ReviewIds.parse(id);
        workerCredentials.packForReview(id).ifPresent(credential ->
                commands.emit(new ActionCommand.FetchDiff(id, parsed.repo(), parsed.prId(), due.commit(),
                        credential, targets.isUntrustedReview(id), state.round())));
    }

    private void post(PostRun run, int revision) {
        Optional<ActionCommand.PostComments> held;
        try {
            held = posts.heldFor(run);
        } catch (PostPendingStore.Unreadable invalid) {
            fail(run, PostingRetry.UNREADABLE);
            return;
        }
        if (held.isEmpty()) {
            fail(run, PostingRetry.MISSING);
            return;
        }
        Optional<String> credential = workerCredentials.packForReview(run.reviewId());
        if (credential.isEmpty()) {
            fail(run, "Posting cannot resume because the provider credential is unavailable.");
            return;
        }
        commands.emit(held.orElseThrow().withDispatchRevision(revision).withScmCredential(credential.orElseThrow()));
        posts.dispatched(run);
    }

    private void fail(PostRun run, String note) {
        if (posts.fail(run, note)) {
            lifecycle.handle(run.reviewId(), new dev.codespire.contract.command.RecordCommand.RecordFailure(
                    run.commit(), "post-comments", false));
        }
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
