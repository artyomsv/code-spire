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
        ResultSaga ports = fixture.saga();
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
        try (Connection c = database.getConnection();
             PreparedStatement ps = c.prepareStatement("""
                     INSERT INTO review_status (review_id, commit_sha, run_token, workspace, slug, pr_id, status)
                     VALUES (?, ?, ?, ?, 'web', 412, 'reviewing')
                     """)) {
            PostRun.of(held).bind(ps);
            ps.setString(4, repo.workspace());
            ps.executeUpdate();
        }
        assertTrue(posts.hold(held));
        posts.dispatched(PostRun.of(held));
    }

    @AfterEach
    void remove() throws SQLException {
        try (Connection c = database.getConnection()) {
            for (String table : List.of("review_thread", "review_event", "review_post_pending", "review_status")) {
                try (PreparedStatement ps = c.prepareStatement("DELETE FROM " + table + " WHERE review_id = ?")) {
                    ps.setString(1, id);
                    ps.executeUpdate();
                }
            }
        }
    }
}
