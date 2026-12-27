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
class LargeReviewRoundTest {
    @Inject PostPendingStore posts;
    @Inject ReviewProjection projection;
    @Inject ReviewThreadView threads;
    @Inject DataSource database;

    private static final Instant START = Instant.parse("2035-01-01T00:00:00Z");
    private static final String TOKEN = "TEST-run-7";
    private final RepoRef repo = new RepoRef("TEST-" + UUID.randomUUID(), "web");
    private final String id = ReviewIds.reviewId(repo, 412);
    private final ResultSagaVerdictFixture fixture = new ResultSagaVerdictFixture();
    private final PostComments held = command();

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

    private PostingRetry recovery(boolean open) {
        PostingRetry retry = new PostingRetry() {
            @Override boolean openAt(RepoRef repo, long pr, String head) { return open; }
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
        var generated = new dev.codespire.contract.event.IntegrationEvent.HarnessReviewGenerated(
                id, 412, COMMIT, 1, held.findings(), List.of());
        saga.acceptHarnessOutcome(generated.toReviewGenerated());
        PostComments original = assertInstanceOf(PostComments.class, fixture.emitted.getFirst());
        assertEquals(TOKEN, original.runToken());
        for (int i = 0; i < 3; i++) {
            saga.postClock = Clock.fixed(START.plusSeconds(120L * i), ZoneOffset.UTC);
            saga.on(new ReviewFailed(id, COMMIT, "post-comments", "limited", true, 1)
                    .withRunToken(TOKEN).withDispatchRevision(i).withPostingLimit(true, 120));
            if (i < 2) sweep(START.plusSeconds(120L * (i + 1)), saga);
        }
        assertEquals(3, fixture.emitted.size());
        assertEquals("post-comments", lifecycle.currentState(id).failurePhase());
        var detail = projection.loadDetail(repo.workspace(), repo.slug(), 412).orElseThrow();
        var binding = new PostingRetry.Binding(id, COMMIT, TOKEN, 2);
        assertEquals(binding, detail.postingRetry());
        assertThrows(PostingRetry.Refused.class, () -> recovery(false).retry(repo, 412, binding));
        PostingRetry action = recovery(true);
        var start = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.Callable<Integer> click = () -> {
            start.await(10, java.util.concurrent.TimeUnit.SECONDS);
            try {
                action.retry(repo, 412, binding);
                return 1;
            } catch (PostingRetry.Refused stale) {
                return 0;
            }
        };
        try (var pool = java.util.concurrent.Executors.newFixedThreadPool(2)) {
            var first = pool.submit(click);
            var second = pool.submit(click);
            assertEquals(1, first.get() + second.get());
        }
        assertThrows(PostingRetry.Refused.class, () -> action.retry(repo, 412, binding));
        projection.projectTerminalFailure(id); // delayed failure must not undo the resume
        assertTrue(posts.revision(PostRun.of(original), 3));
        assertEquals(1, projection.currentAttempt(id));
        assertNull(projection.loadDetail(repo.workspace(), repo.slug(), 412).orElseThrow().postingRetry());
        saga.acceptHarnessOutcome(generated.toReviewGenerated());
        saga.workerCredentials = new dev.codespire.orchestrator.provider.WorkerCredentials() {
            @Override public java.util.Optional<String> packForReview(String id) {
                return java.util.Optional.of("TEST-rotated");
            }
        };
        sweep(START.plusSeconds(359), saga);
        assertEquals(3, fixture.emitted.size());
        sweep(START.plusSeconds(360), saga);
        assertEquals(original.withDispatchRevision(3).withScmCredential("TEST-rotated"), fixture.emitted.getLast());
        var result = new CommentsPosted(id, 412, COMMIT, "review:701", readBack(), List.of(),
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
        assertThrows(PostingRetry.Refused.class, () -> action.retry(repo, 412, binding));
    }

    @Test
    void staleClosedUnreadableAndMissingPostsRejectWithoutDispatch() throws Exception {
        header(1);
        var run = PostRun.of(held);
        assertTrue(posts.hold(held));
        assertTrue(posts.fail(run, "TEST"));
        var action = recovery(true);
        var binding = new PostingRetry.Binding(id, COMMIT, TOKEN, 0);
        for (var stale : List.of(new PostingRetry.Binding("other", COMMIT, TOKEN, 0),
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
                var detail = projection.loadDetail(repo.workspace(), repo.slug(), 412).orElseThrow();
                assertNull(detail.postingRetry());
                assertEquals(reason, detail.postingUnavailable());
                assertEquals(reason, assertThrows(PostingRetry.Refused.class,
                        () -> action.retry(repo, 412, binding)).getMessage());
            }
        }
        sweep(START);
        assertTrue(fixture.emitted.isEmpty());
    }

    private void resumeAt(Instant due, int revision) {
        assertTrue(fixture.handledCommands.isEmpty());
        assertTrue(posts.pending(PostRun.of(held)));
        sweep(due.minusMillis(1));
        assertEquals(revision - 1, fixture.emitted.size());
        sweep(due);
        sweep(due);
        assertEquals(revision, fixture.emitted.size());
        assertEquals(held.withDispatchRevision(revision).withScmCredential("packed-cred"), fixture.emitted.getLast());
    }

    private void completeOnce(ResultSaga saga) throws SQLException {
        List<PostedInline> inline = readBack();
        CommentsPosted result = new CommentsPosted(id, 412, COMMIT, "review:701", inline, List.of(),
                REQUEST_CHANGES, "701", "https://example.invalid/reviews/701", null, TOKEN, 3);
        saga.on(result);
        receiver().on(result);
        sweep(START.plusSeconds(600));
        assertEquals(3, fixture.emitted.size());
        assertTrue(posts.heldFor(PostRun.of(held)).isEmpty());
        assertEquals(List.of(new RecordCommentsPosted(COMMIT, "review:701", 100)), fixture.handledCommands);
        assertEquals(List.of(new ReviewCompleted(COMMIT, "review:701")), new ReviewLifecycle().decide(
                fixture.handledCommands.getFirst(), saga.lifecycle.currentState(id)));
        assertEquals(new HashSet<>(inline), storedThreads());
        assertCompleted(result);
    }

    private void assertCompleted(CommentsPosted result) throws SQLException {
        try (Connection c = database.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT status, post_state, posted_verdict, posted_review_ref, posted_review_url,
                            (SELECT count(*) FROM review_event e
                              WHERE e.review_id = s.review_id AND e.type = 'CommentsPosted') AS completions
                     FROM review_status s WHERE s.review_id = ?
                     """)) {
            ps.setString(1, id);
            try (ResultSet row = ps.executeQuery()) {
                assertTrue(row.next());
                assertEquals("completed", row.getString("status"));
                assertEquals("posted", row.getString("post_state"));
                assertEquals(result.postedVerdict().name(), row.getString("posted_verdict"));
                assertEquals(result.reviewRef(), row.getString("posted_review_ref"));
                assertEquals(result.reviewUrl(), row.getString("posted_review_url"));
                assertEquals(1, row.getInt("completions"));
            }
        }
    }

    private Set<PostedInline> storedThreads() throws SQLException {
        Set<PostedInline> found = new HashSet<>();
        try (Connection c = database.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     SELECT thread_ref, path, line FROM review_thread WHERE review_id = ? AND is_finding
                     """)) {
            ps.setString(1, id);
            try (ResultSet rows = ps.executeQuery()) {
                while (rows.next()) found.add(new PostedInline(rows.getString(1), rows.getString(2), rows.getInt(3)));
            }
        }
        return found;
    }

    private ResultSaga receiver() {
        ResultSaga saga = fixture.saga();
        saga.projection = projection;
        saga.postPending = posts;
        saga.threads = threads;
        saga.postClock = Clock.fixed(START.plusSeconds(60), ZoneOffset.UTC);
        saga.reviewPolicy = new ReviewPolicy() {
            @Override public int maxAttempts() { return 3; }
            @Override public Duration retryDelay(int attempt) { return Duration.ofSeconds(5); }
        };
        return saga;
    }

    private void sweep(Instant at) {
        sweep(at, fixture.saga());
    }

    private void sweep(Instant at, ResultSaga ports) {
        ReviewRetryScheduler restarted = new ReviewRetryScheduler();
        restarted.posts = posts;
        restarted.projection = projection;
        restarted.lifecycle = ports.lifecycle;
        restarted.commands = ports.commands;
        restarted.workerCredentials = ports.workerCredentials;
        restarted.clock = Clock.fixed(at, ZoneOffset.UTC);
        restarted.dispatchDueRetries();
    }

    private PostComments command() {
        List<Severity> mix = List.of(NIT, MINOR, BLOCKER, INFO, MAJOR);
        List<Finding> findings = IntStream.range(0, 100).mapToObj(i -> new Finding("src/New.java",
                new LineRange(100 - i, 100 - i), mix.get(i % 5), "item" + (100 - i) + "!", null)).toList();
        return new PostComments(id, repo, 412, COMMIT,
                new ReviewResult(findings, "TEST-round-summary", ModelUsage.of("TEST-model", 1, 1)), null)
                .withVerdict(REQUEST_CHANGES, REQUEST_CHANGES, true).withRunToken(TOKEN);
    }

    private List<PostedInline> readBack() {
        List<Finding> ranked = held.findings().findings().stream()
                .sorted(java.util.Comparator.comparing(Finding::severity)).toList();
        return IntStream.range(0, ranked.size()).mapToObj(i -> {
            Finding finding = ranked.get(i);
            int review = i < 50 ? 701 : i < 75 ? 702 : 703;
            int line = finding.range().startLine();
            return new PostedInline(String.valueOf(review * 1000 + line), finding.path(), line);
        }).toList();
    }

    private void seed() throws SQLException {
        header(null);
        assertTrue(posts.hold(held));
        posts.dispatched(PostRun.of(held));
    }

    private void header(Integer round) throws SQLException {
        try (Connection c = database.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     INSERT INTO review_status (review_id, commit_sha, run_token, workspace, slug, pr_id, status, run_round)
                     VALUES (?, ?, ?, ?, 'web', 412, 'reviewing', ?)
                     """)) {
            PostRun.of(held).bind(ps);
            ps.setString(4, repo.workspace());
            ps.setObject(5, round, java.sql.Types.INTEGER);
            ps.executeUpdate();
        }
    }

    @AfterEach
    void remove() throws SQLException {
        try (Connection c = database.getConnection()) {
            try (PreparedStatement ps = c.prepareStatement("DELETE FROM event_log WHERE stream_id = ?")) {
                ps.setString(1, id);
                ps.executeUpdate();
            }
            for (String sql : List.of("DELETE FROM review_thread WHERE review_id = ?",
                    "DELETE FROM review_event WHERE review_id = ?",
                    "DELETE FROM review_post_pending WHERE review_id = ?",
                    "DELETE FROM review_status WHERE review_id = ?")) {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setString(1, id);
                    ps.executeUpdate();
                }
            }
        }
    }
}
