package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.FindingProjection;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Force the real completion transaction to lose its first timeline sequence to a committed writer. */
@QuarkusTest
class PostTimelineContentionIT extends PostStoreFixture {
    private static final Duration LIMIT = Duration.ofSeconds(20);
    private static final String URL = "https://example.test/reviews/7";

    @Inject ResultSaga saga;
    @Inject ReviewLifecycleService lifecycle;
    @Inject FindingProjection findings;

    @Test
    void completesOnceWhenAnotherWriterTakesTheCommentsPostedSequence() throws Exception {
        CommentsPosted result = pendingPost();
        // Let the asynchronous domain projector finish before reserving the next sequence.
        await().atMost(LIMIT).until(() -> timeline().contains("1:domain:ReviewRequested"));

        deliverAgainstCompetitor(result);

        await().atMost(LIMIT).until(() -> timeline().contains("4:domain:ReviewCompleted"));
        assertCompleted();
        saga.on(result);
        assertCompleted();
    }

    private CommentsPosted pendingPost() {
        lifecycle.handle(fixtureId, new RecordCommand.RequestReview(COMMIT, "OPENED", false));
        projection.registerRunHeader(new ReviewProjection.RunHeader(fixtureId, 1, ReviewIds.parse(fixtureId).repo(),
                7, "TEST-title", "alice", "TEST-id", "feature", "main", COMMIT, URL, "github"));
        PostComments post = post(fixtureId, projection.runTokenOf(fixtureId).orElseThrow(), "TEST-finding");
        findings.recordGenerated(fixtureId, 1, COMMIT, post.findings().findings());
        assertTrue(store.hold(post));
        PostRun run = PostRun.of(post);
        store.dispatched(run);
        assertTrue(store.revision(run, post.dispatchRevision()));
        return new CommentsPosted(fixtureId, 7, COMMIT, "TEST-summary",
                List.of(new CommentsPosted.PostedInline("TEST-inline", "src/TEST.java", 3)), List.of(),
                post.verdict(), "TEST-review", URL, null, post.runToken(), post.dispatchRevision());
    }

    private void deliverAgainstCompetitor(CommentsPosted result) throws Exception {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try (Connection writer = dataSource.getConnection()) {
            assertTrue(writer.getAutoCommit());
            writer.setAutoCommit(false);
            try {
                int pid = reserveSequence(writer);
                Future<?> delivery = worker.submit(() -> saga.on(result));
                await().atMost(LIMIT).until(() -> delivery.isDone() || blockedInsert(pid));
                if (delivery.isDone()) delivery.get(1, TimeUnit.SECONDS);
                assertTrue(blockedInsert(pid), "completion must wait on the competing INSERT");
                writer.commit();
                delivery.get(LIMIT.toSeconds(), TimeUnit.SECONDS);
            } finally {
                writer.rollback();
                writer.setAutoCommit(true);
            }
        } finally {
            worker.shutdownNow();
            assertTrue(worker.awaitTermination(LIMIT.toSeconds(), TimeUnit.SECONDS));
        }
    }

    private int reserveSequence(Connection writer) throws SQLException {
        try (PreparedStatement ps = writer.prepareStatement("""
                INSERT INTO review_event (review_id, seq, lane, type)
                SELECT ?, COALESCE(MAX(seq), 0) + 1, 'TEST', 'Competitor' FROM review_event WHERE review_id = ?
                RETURNING seq, pg_backend_pid()
                """)) {
            ps.setQueryTimeout(5);
            ps.setString(1, fixtureId);
            ps.setString(2, fixtureId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(2, rs.getInt(1));
                return rs.getInt(2);
            }
        }
    }

    // Read activity in a fresh transaction on each poll so PostgreSQL cannot reuse a statistics snapshot.
    private boolean blockedInsert(int pid) throws SQLException {
        try (Connection observer = dataSource.getConnection();
             PreparedStatement ps = observer.prepareStatement("""
                     SELECT 1 FROM pg_stat_activity
                     WHERE wait_event_type = 'Lock' AND query ILIKE '%INSERT INTO review_event%'
                       AND ? = ANY(pg_blocking_pids(pid))
                     """)) {
            ps.setQueryTimeout(5);
            ps.setInt(1, pid);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    private List<String> timeline() throws SQLException {
        return rows("SELECT seq || ':' || lane || ':' || type FROM review_event WHERE review_id = ? ORDER BY seq");
    }

    private void assertCompleted() throws SQLException {
        assertEquals(List.of("1:domain:ReviewRequested", "2:TEST:Competitor", "3:result:CommentsPosted",
                "4:domain:ReviewCompleted"), timeline());
        assertEquals(List.of("1 inline comments"), rows("""
                SELECT detail FROM review_event WHERE review_id = ? AND type = 'CommentsPosted'
                """));
        assertEquals(List.of("finding:TEST-inline", "summary:TEST-summary"), rows("""
                SELECT CASE WHEN is_finding AND is_ours AND path = 'src/TEST.java' AND line = 3
                            THEN 'finding:' WHEN is_summary THEN 'summary:' END || thread_ref
                FROM review_thread WHERE review_id = ? ORDER BY thread_ref
                """));
        assertEquals(List.of("TEST-inline"), rows("SELECT thread_ref FROM review_finding WHERE review_id = ?"));
        assertEquals(List.of(URL), rows("""
                SELECT posted_review_url FROM review_status WHERE review_id = ? AND status = 'completed'
                  AND post_state = 'posted' AND retry_at IS NULL AND last_summary_comment_id = 'TEST-summary'
                  AND posted_verdict = 'APPROVE' AND posted_review_ref = 'TEST-review'
                """));
        assertTrue(stored(fixtureId).isEmpty());
        assertEquals(ReviewState.Status.COMPLETED, lifecycle.currentState(fixtureId).status());
        assertEquals(List.of("ReviewRequested", "ReviewCompleted"),
                rows("SELECT event_type FROM event_log WHERE stream_id = ? ORDER BY sequence"));
    }

    private List<String> rows(String sql) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setQueryTimeout(5);
            ps.setString(1, fixtureId);
            try (ResultSet rs = ps.executeQuery()) {
                List<String> values = new ArrayList<>();
                while (rs.next()) values.add(rs.getString(1));
                return values;
            }
        }
    }

    @AfterEach
    void removeHistoryAndThreads() throws SQLException {
        try (Connection c = dataSource.getConnection()) {
            for (String sql : List.of("DELETE FROM review_finding WHERE review_id = ?",
                    "DELETE FROM review_thread WHERE review_id = ?", "DELETE FROM review_event WHERE review_id = ?",
                    "DELETE FROM event_log WHERE stream_id = ?")) {
                try (PreparedStatement ps = c.prepareStatement(sql)) {
                    ps.setQueryTimeout(5);
                    ps.setString(1, fixtureId);
                    ps.executeUpdate();
                }
            }
        }
    }
}
