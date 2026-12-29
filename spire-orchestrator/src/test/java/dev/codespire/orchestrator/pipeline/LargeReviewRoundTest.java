package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.command.RecordCommand.RecordCommentsPosted;
import dev.codespire.contract.event.DomainEvent.ReviewCompleted;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted.PostedInline;
import dev.codespire.contract.event.IntegrationEvent.PostProgress;
import dev.codespire.contract.event.IntegrationEvent.ReviewFailed;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewLifecycle;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.LineRange;
import dev.codespire.contract.review.ModelUsage;
import dev.codespire.contract.review.ReviewResult;
import dev.codespire.contract.review.Severity;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.orchestrator.policy.ReviewPolicy;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.readmodel.ReviewThreadView;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.IntStream;

import static dev.codespire.contract.review.ReviewVerdict.REQUEST_CHANGES;
import static dev.codespire.contract.review.Severity.*;
import static dev.codespire.orchestrator.pipeline.ResultSagaVerdictFixture.COMMIT;
import static org.junit.jupiter.api.Assertions.*;

/** The broker sequence from LargeReviewDeliveryTest, on the receiving side of the service boundary. */
@QuarkusTest
class LargeReviewRoundTest extends LargeRoundFixture {
    @Test
    void onlyTheFinalResultCompletesTheRoundEvenAfterRedelivery() throws SQLException {
        seed();
        ResultSaga saga = receiver();
        PostProgress first = new PostProgress(id, COMMIT, TOKEN, 1, 0, START.plusSeconds(60));
        saga.on(first);
        saga.on(first);
        resumeAt(first.resumeAt(), 1);
        assertEquals(1, projection.currentAttempt(id));

        ReviewFailed refused = new ReviewFailed(id, COMMIT, "post-comments", "Content creation limited.", true, 1)
                .withRunToken(TOKEN).withDispatchRevision(1).withPostingLimit(true, 120);
        saga.on(refused);
        saga.on(refused);
        resumeAt(START.plusSeconds(180), 2);

        PostProgress second = new PostProgress(id, COMMIT, TOKEN, 2, 2, START.plusSeconds(240));
        saga.on(second);
        saga.on(first);
        resumeAt(second.resumeAt(), 3);
        assertEquals(2, projection.currentAttempt(id));
        completeOnce(saga);
    }

    @Inject dev.codespire.orchestrator.lifecycle.ReviewLifecycleService lifecycle;
    @Inject dev.codespire.orchestrator.review.run.ReviewRoundLock rounds;

    @Test
    void conflictResponsesOnlyExposeKnownOperatorMessages() {
        assertEquals(PostingRetry.STALE, new PostingRetry.Refused("TEST database diagnostics").operatorMessage());
        assertEquals(PostingRetry.UNREADABLE, new PostingRetry.Refused(PostingRetry.UNREADABLE).operatorMessage());
    }

    private enum Pull { OPEN, CLOSED }

    private PostingRetry recovery(Pull state) {
        PostingRetry retry = new PostingRetry() {
            @Override boolean openAt(RepoRef repo, long pr, String head) { return state == Pull.OPEN; }
        };
        retry.posts = posts;
        retry.rounds = rounds;
        retry.lifecycle = lifecycle;
        retry.projection = projection;
        return retry;
    }

    @Test
    void exhaustedHarnessPostResumesOnceOnTheSameRoundWithFreshCredentials() throws Exception {
        header(1);
        lifecycle.handle(id, new dev.codespire.contract.command.RecordCommand.RequestReview(COMMIT, "TEST", false));
        ResultSaga saga = receiver();
        saga.lifecycle = lifecycle;
        dev.codespire.contract.event.IntegrationEvent.HarnessReviewGenerated generated = new dev.codespire.contract.event.IntegrationEvent.HarnessReviewGenerated(
                id, 412, COMMIT, 1, held.findings(), List.of());
        saga.acceptHarnessOutcome(generated.toReviewGenerated());
        PostComments original = assertInstanceOf(PostComments.class, fixture.emitted.getFirst());
        assertEquals(TOKEN, original.runToken());
        exhaust(saga);
        dev.codespire.orchestrator.readmodel.ReviewDetail detail = projection.loadDetail(repo.workspace(), repo.slug(), 412).orElseThrow();
        PostingRetry.Binding binding = new PostingRetry.Binding(id, COMMIT, TOKEN, 2);
        assertEquals(binding, detail.postingRetry());
        assertThrows(PostingRetry.Refused.class, () -> recovery(Pull.CLOSED).retry(repo, 412, binding));
        PostingRetry action = recovery(Pull.OPEN);
        retryConcurrently(action, binding);
        projection.projectTerminalFailure(id); // delayed failure must not undo the resume
        assertTrue(posts.revision(PostRun.of(original), 3));
        assertEquals(1, projection.currentAttempt(id));
        assertNull(projection.loadDetail(repo.workspace(), repo.slug(), 412).orElseThrow().postingRetry());
        saga.acceptHarnessOutcome(generated.toReviewGenerated());
        verifyRecovery(saga, original, binding);
    }

    private void exhaust(ResultSaga saga) {
        for (int i = 0; i < 3; i++) {
            saga.postClock = Clock.fixed(START.plusSeconds(120L * i), ZoneOffset.UTC);
            saga.on(new ReviewFailed(id, COMMIT, "post-comments", "limited", true, 1)
                    .withRunToken(TOKEN).withDispatchRevision(i).withPostingLimit(true, 120));
            if (i < 2) sweep(START.plusSeconds(120L * (i + 1)), saga);
        }
        assertEquals(3, fixture.emitted.size());
        assertEquals("post-comments", lifecycle.currentState(id).failurePhase());
    }

    private void retryConcurrently(PostingRetry action, PostingRetry.Binding binding) throws Exception {
        java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.Callable<Integer> click = () -> {
            start.await(10, java.util.concurrent.TimeUnit.SECONDS);
            try {
                action.retry(repo, 412, binding);
                return 1;
            } catch (PostingRetry.Refused stale) {
                return 0;
            }
        };
        try (java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.concurrent.Future<Integer> first = pool.submit(click);
            java.util.concurrent.Future<Integer> second = pool.submit(click);
            assertEquals(1, first.get() + second.get());
        }
        assertThrows(PostingRetry.Refused.class, () -> action.retry(repo, 412, binding));
    }

    private void verifyRecovery(ResultSaga saga, PostComments original, PostingRetry.Binding binding) throws SQLException {
        saga.workerCredentials = new dev.codespire.orchestrator.provider.WorkerCredentials() {
            @Override public java.util.Optional<String> packForReview(String id) {
                return java.util.Optional.of("TEST-rotated");
            }
        };
        sweep(START.plusSeconds(359), saga);
        assertEquals(3, fixture.emitted.size());
        sweep(START.plusSeconds(360), saga);
        assertEquals(original.withDispatchRevision(3).withScmCredential("TEST-rotated"), fixture.emitted.getLast());
        CommentsPosted result = new CommentsPosted(id, 412, COMMIT, "review:701", readBack(), List.of(),
                REQUEST_CHANGES, "701", "https://example.invalid/reviews/701", null, TOKEN, 3);
        saga.on(result);
        saga.on(result);
        assertCompleted(result);
        assertEquals(1, lifecycle.currentState(id).round());
        assertEquals(dev.codespire.contract.lifecycle.ReviewState.Status.COMPLETED, lifecycle.currentState(id).status());
        assertEquals(4, fixture.emitted.size());
        assertTrue(fixture.emitted.stream().allMatch(PostComments.class::isInstance));
        assertTrue(projection.chargeLines(id).isEmpty());
        assertTrue(posts.heldFor(PostRun.of(original)).isEmpty());
        assertThrows(PostingRetry.Refused.class, () -> recovery(Pull.OPEN).retry(repo, 412, binding));
    }

    @Test
    void staleClosedUnreadableAndMissingPostsRejectWithoutDispatch() throws Exception {
        header(1);
        PostRun run = PostRun.of(held);
        assertTrue(posts.hold(held));
        assertTrue(posts.fail(run, "TEST"));
        PostingRetry action = recovery(Pull.OPEN);
        PostingRetry.Binding binding = new PostingRetry.Binding(id, COMMIT, TOKEN, 0);
        for (PostingRetry.Binding stale : List.of(new PostingRetry.Binding("other", COMMIT, TOKEN, 0),
                new PostingRetry.Binding(id, "other", TOKEN, 0), new PostingRetry.Binding(id, COMMIT, "other", 0),
                new PostingRetry.Binding(id, COMMIT, TOKEN, 1))) {
            assertThrows(PostingRetry.Refused.class, () -> action.retry(repo, 412, stale));
        }
        projection.setPrState(id, "CLOSED");
        assertThrows(PostingRetry.Refused.class, () -> action.retry(repo, 412, binding));
        projection.setPrState(id, "OPEN");
        // No matching failed aggregate. The conditional update must roll back.
        assertThrows(PostingRetry.Refused.class, () -> action.retry(repo, 412, binding));
        posts.checkFailure(run, 0);
        try (Connection c = database.getConnection()) {
            for (String reason : List.of(PostingRetry.UNREADABLE, PostingRetry.MISSING)) {
                String sql = reason.equals(PostingRetry.UNREADABLE)
                        ? "UPDATE review_post_pending SET post = 'invalid' WHERE review_id = ?"
                        : "DELETE FROM review_post_pending WHERE review_id = ?";
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setString(1, id);
                    assertEquals(1, ps.executeUpdate());
                }
                dev.codespire.orchestrator.readmodel.ReviewDetail detail = projection.loadDetail(repo.workspace(), repo.slug(), 412).orElseThrow();
                assertNull(detail.postingRetry());
                assertEquals(reason, detail.postingUnavailable());
                assertEquals(reason, assertThrows(PostingRetry.Refused.class,
                        () -> action.retry(repo, 412, binding)).getMessage());
            }
        }
        sweep(START);
        assertTrue(fixture.emitted.isEmpty());
    }

}
