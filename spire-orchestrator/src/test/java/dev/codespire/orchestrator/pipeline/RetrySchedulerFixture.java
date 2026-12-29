package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.DomainEvent;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.factory.FixTargets;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.provider.WorkerCredentials;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.readmodel.ReviewProjection.RetryClaim;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

abstract class RetrySchedulerFixture {
    static final RepoRef REPO = new RepoRef("TEST-ws", "TEST-repo");
    static final String REVIEW_ID = ReviewIds.reviewId(REPO, 7L);
    static final String COMMIT = "0123456789abcdef0123456789abcdef01234567";
    static final String RUN_TOKEN = "TEST-run";

    final List<ActionCommand> emitted = new ArrayList<>();
    final List<String> asked = new ArrayList<>();
    final List<String> released = new ArrayList<>();

    /** What the aggregate says: in progress on {@link #COMMIT} unless a test ends it. */
    String phase = "pending";
    String token = RUN_TOKEN;
    RuntimeException readFailure;
    final List<RetryClaim> deferred = new ArrayList<>();
    final List<String> failures = new ArrayList<>();
    final List<RecordCommand> recorded = new ArrayList<>();
    ReviewState.Status status = ReviewState.Status.REVIEWING;
    String currentCommit = COMMIT;
    int claimedRound = 1;
    int currentRound = 1;
    Runnable beforeLock = () -> {};
    Runnable afterLock = () -> {};

    static ActionCommand.PostComments post() {
        return new ActionCommand.PostComments(REVIEW_ID, REPO, 7L, COMMIT,
                new ReviewResult(List.of(), "TEST-summary", ModelUsage.of("TEST-model", 1, 1)), "TEST-old")
                .withRunToken(RUN_TOKEN);
    }

    ReviewRetryScheduler scheduler(ActionCommand.PostComments held) {
        ReviewRetryScheduler scheduler = new ReviewRetryScheduler();
        scheduler.projection = projection();
        scheduler.workerCredentials = new WorkerCredentials() {
            @Override
            public Optional<String> packForReview(String reviewId) {
                return Optional.of("TEST-packed");
            }
        };
        scheduler.commands = new CommandsEmitter() {
            @Override
            public void emit(ActionCommand command) {
                emitted.add(command);
            }
        };
        scheduler.targets = new FixTargets() {
            @Override
            public boolean isUntrustedReview(String reviewId) {
                return false;
            }
        };
        scheduler.posts = store(held);
        scheduler.lifecycle = lifecycle();
        return scheduler;
    }

    ReviewProjection projection() {
        return new ReviewProjection() {
            @Override
            public List<RetryClaim> claimRuns(Instant now) {
                return List.of(new RetryClaim(REVIEW_ID, COMMIT, RUN_TOKEN, phase, null, 0, claimedRound));
            }

            @Override
            public void rescheduleRetry(RetryClaim claim, Instant dueAt) {
                deferred.add(claim);
            }
        };
    }

    PostPendingStore store(ActionCommand.PostComments held) {
        return new PostPendingStore() {
            @Override void underLock(String id, Runnable work) {
                beforeLock.run();
                work.run();
                afterLock.run();
            }
            @Override boolean current(RetryClaim due) { return token.equals(due.token()); }
            @Override void dispatched(PostRun run) { assertEquals(RUN_TOKEN, run.token()); }
            @Override void discard(PostRun run) { released.add(run.reviewId()); }

            @Override
            Optional<ActionCommand.PostComments> heldFor(PostRun run) {
                asked.add(run.reviewId() + "|" + run.commit() + "|" + run.token());
                if (readFailure != null) throw readFailure;
                return Optional.ofNullable(held);
            }

            @Override
            boolean fail(PostRun run, String note, Pause pause) {
                failures.add(note);
                return true;
            }
        };
    }

    ReviewLifecycleService lifecycle() {
        return new ReviewLifecycleService() {
            @Override
            public List<DomainEvent> handle(String id, RecordCommand command) {
                recorded.add(command);
                return command instanceof RecordCommand.RecordFailure failure
                        ? List.of(new DomainEvent.ReviewFailedTerminally(failure.commit(), failure.phase())) : List.of();
            }

            @Override
            public ReviewState currentState(String reviewId) {
                return new ReviewState(reviewId, REPO, 7L, status, currentCommit, java.util.Set.of(), null,
                        java.util.Map.of(), java.util.Set.of(), currentRound);
            }
        };
    }
}
