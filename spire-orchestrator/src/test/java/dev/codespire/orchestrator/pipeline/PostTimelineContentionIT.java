package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.command.ActionCommand.PostComments;
import dev.codespire.contract.command.RecordCommand;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.contract.review.FindingVerdict;
import dev.codespire.contract.review.ReviewVerdict;
import dev.codespire.contract.scm.ThreadRef;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.FindingProjection;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.readmodel.ReviewThreadView;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Force the real completion transaction to lose a timeline sequence to a committed writer. */
@QuarkusTest
class PostTimelineContentionIT extends PostStoreFixture {
    private static final Duration LIMIT = Duration.ofSeconds(20);
    private static final String URL = "https://example.test/reviews/7";

    @Inject ResultSaga saga;
    @Inject ReviewLifecycleService lifecycle;
    @Inject FindingProjection findings;
    @Inject ReviewThreadView threads;

    @Test
    void completesOnceWhenAnotherWriterTakesTheCommentsPostedSequence() throws Exception {
        CommentsPosted result = pendingPost(List.of());
        deliverAgainstCompetitor(result, 1);
        verifyDeliveryAndReplay(result, List.of("1:domain:ReviewRequested", "2:TEST:Competitor",
                "3:result:CommentsPosted", "4:domain:ReviewCompleted"), List.of());
    }

    @ParameterizedTest(name = "{1} retries after the competitor takes the second sequence")
    @CsvSource({"RESOLVED, ThreadResolved, resolved, true", "STILL_OPEN, ThreadReplied, still open, false"})
    void preservesCommentsPostedWhenTheThreadOutcomeCollides(FindingVerdict.Status status, String type,
                                                            String detail, boolean resolved) throws Exception {
        CommentsPosted result = pendingPost(List.of(
                new CommentsPosted.ThreadOutcome("TEST-prior", status, "TEST-reply", resolved)));
        threads.markFindingThread(fixtureId, new ThreadRef("TEST-prior"), "src/Old.java", 8);

        deliverAgainstCompetitor(result, 2);

        verifyDeliveryAndReplay(result, List.of("1:domain:ReviewRequested", "2:result:CommentsPosted",
                "3:TEST:Competitor", "4:result:" + type, "5:domain:ReviewCompleted"),
                List.of(detail + ":TEST-prior:" + resolved));
    }

    @Test
    void rollsBackAfterThreadRetryAndReplaysTheSamePostOnce() throws Exception {
        CommentsPosted result = pendingPost(List.of(new CommentsPosted.ThreadOutcome(
                "TEST-prior", FindingVerdict.Status.RESOLVED, "TEST-reply", true)));
        threads.markFindingThread(fixtureId, new ThreadRef("TEST-prior"), "src/Old.java", 8);
        await().atMost(LIMIT).until(() -> timeline().equals(List.of("1:domain:ReviewRequested")));
        PostCompletionFault fault = new PostCompletionFault(dataSource, fixtureId);
        String before = fault.snapshot();
        try (fault) {
            fault.install();
            ExecutionException failure = assertThrows(ExecutionException.class,
                    () -> deliverAgainstCompetitor(result, 2));
            fault.assertTriggered(failure);
        }

        assertEquals(List.of("1:domain:ReviewRequested", "3:TEST:Competitor"), timeline());
        assertEquals(before, fault.snapshot());
        assertEquals(ReviewState.Status.REVIEWING, lifecycle.currentState(fixtureId).status());
        assertTrue(store.revision(new PostRun(fixtureId, COMMIT, result.runToken()), result.dispatchRevision()));

        saga.on(result);
        verifyDeliveryAndReplay(result, List.of("1:domain:ReviewRequested", "3:TEST:Competitor",
                "4:result:CommentsPosted", "5:result:ThreadResolved", "6:domain:ReviewCompleted"),
                List.of("resolved:TEST-prior:true"));
    }

    private void verifyDeliveryAndReplay(CommentsPosted result, List<String> expected,
                                         List<String> outcome) throws SQLException {
        await().atMost(LIMIT).until(() -> timeline().contains(expected.getLast()));
        assertCompleted(expected, outcome);
        saga.on(result);
        assertCompleted(expected, outcome);
    }

    @Test
    void attachesEarlierThreadsWithoutConsumingTheCurrentPost() throws SQLException {
        PostComments first = firstRound();
        lifecycle.handle(fixtureId, new RecordCommand.RequestReview(COMMIT, ReviewRerunService.RERUN, true));
        projection.markRerunStarted(fixtureId, 2);
        CommentsPosted current = holdRound(generated(2), List.of());
        String pending = stored(fixtureId).orElseThrow();
        threads.markFindingThread(fixtureId, new ThreadRef("TEST-prior"), "src/Old.java", 8);

        saga.on(new CommentsPosted(fixtureId, 7, COMMIT, "TEST-old-summary",
                List.of(new CommentsPosted.PostedInline("TEST-old-inline", "src/TEST.java", 3)),
                List.of(new CommentsPosted.ThreadOutcome("TEST-prior", FindingVerdict.Status.RESOLVED, null, true)),
                ReviewVerdict.REQUEST_CHANGES, "TEST-old-review", URL, null, first.runToken()));

        assertEarlierThreads();
        assertEquals(pending, stored(fixtureId).orElseThrow());
        assertEquals(ReviewState.Status.REVIEWING, lifecycle.currentState(fixtureId).status());
        assertEquals(List.of(current.runToken()), rows("""
                SELECT run_token FROM review_status WHERE review_id = ? AND run_round = 2 AND post_state = 'pending'
                  AND posted_verdict IS NULL AND posted_review_ref IS NULL AND last_summary_comment_id IS NULL
                """));

        saga.on(current);
        await().atMost(LIMIT).until(() -> timeline().stream().anyMatch(line -> line.endsWith(":domain:ReviewCompleted")));
        assertEquals(2, findings.findByThread(fixtureId, "TEST-inline").orElseThrow().round());
        assertEquals(1, findings.findByThread(fixtureId, "TEST-old-inline").orElseThrow().round());
        assertPosted();
    }

    private void assertEarlierThreads() throws SQLException {
        assertEquals(List.of("finding:TEST-old-inline", "summary:TEST-old-summary", "resolved:TEST-prior"), rows("""
                SELECT CASE WHEN resolved THEN 'resolved:' WHEN is_summary THEN 'summary:'
                            WHEN is_finding AND is_ours AND path = 'src/TEST.java' AND line = 3 THEN 'finding:'
                       END || thread_ref FROM review_thread WHERE review_id = ? ORDER BY thread_ref
                """));
        assertEquals(List.of("1:TEST-old-inline", "2:waiting"), rows("""
                SELECT round || ':' || COALESCE(thread_ref, 'waiting') FROM review_finding
                WHERE review_id = ? ORDER BY round
                """));
        assertEquals(List.of("ThreadResolved:TEST-prior"), rows("""
                SELECT type || ':' || COALESCE(thread_ref, '') FROM review_event
                WHERE review_id = ? AND type IN ('ThreadResolved', 'CommentsPosted')
                """));
    }

    private CommentsPosted pendingPost(List<CommentsPosted.ThreadOutcome> outcomes) {
        return holdRound(firstRound(), outcomes);
    }

    private PostComments firstRound() {
        lifecycle.handle(fixtureId, new RecordCommand.RequestReview(COMMIT, "OPENED", false));
        projection.registerRunHeader(new ReviewProjection.RunHeader(fixtureId, 1, ReviewIds.parse(fixtureId).repo(),
                7, "TEST-title", "alice", "TEST-id", "feature", "main", COMMIT, URL, "github"));
        return generated(1);
    }

    private PostComments generated(int round) {
        PostComments post = post(fixtureId, projection.runTokenOf(fixtureId).orElseThrow(), "TEST-finding");
        findings.recordGenerated(fixtureId, round, COMMIT, post.findings().findings());
        return post;
    }

    private CommentsPosted holdRound(PostComments post, List<CommentsPosted.ThreadOutcome> outcomes) {
        assertTrue(store.hold(post));
        PostRun run = PostRun.of(post);
        store.dispatched(run);
        assertTrue(store.revision(run, post.dispatchRevision()));
        return new CommentsPosted(fixtureId, 7, COMMIT, "TEST-summary",
                List.of(new CommentsPosted.PostedInline("TEST-inline", "src/TEST.java", 3)), outcomes,
                post.verdict(), "TEST-review", URL, null, post.runToken(), post.dispatchRevision());
    }

    private void deliverAgainstCompetitor(CommentsPosted result, int offset) throws Exception {
        // Let the asynchronous domain projector finish before reserving N + offset.
        await().atMost(LIMIT).until(() -> timeline().contains("1:domain:ReviewRequested"));
        ExecutorService worker = Executors.newSingleThreadExecutor();
        try (Connection writer = dataSource.getConnection()) {
            assertTrue(writer.getAutoCommit());
            writer.setAutoCommit(false);
            try {
                int pid = reserveSequence(writer, offset);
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

    private int reserveSequence(Connection writer, int offset) throws SQLException {
        try (PreparedStatement ps = writer.prepareStatement("""
                INSERT INTO review_event (review_id, seq, lane, type)
                SELECT ?, COALESCE(MAX(seq), 0) + ?, 'TEST', 'Competitor' FROM review_event WHERE review_id = ?
                RETURNING seq, pg_backend_pid()
                """)) {
            ps.setQueryTimeout(5);
            ps.setString(1, fixtureId);
            ps.setInt(2, offset);
            ps.setString(3, fixtureId);
            try (ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next());
                assertEquals(1 + offset, rs.getInt(1));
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

    private void assertCompleted(List<String> expected, List<String> outcome) throws SQLException {
        assertEquals(expected, timeline());
        assertEquals(outcome, rows("""
                SELECT e.detail || ':' || e.thread_ref || ':' || t.resolved::text
                FROM review_event e JOIN review_thread t USING (review_id, thread_ref)
                WHERE e.review_id = ? AND e.type IN ('ThreadResolved', 'ThreadReplied')
                """));
        assertEquals(List.of("1 inline comments"), rows("""
                SELECT detail FROM review_event WHERE review_id = ? AND type = 'CommentsPosted'
                """));
        assertEquals(List.of("finding:TEST-inline", "summary:TEST-summary"), rows("""
                SELECT CASE WHEN is_finding AND is_ours AND path = 'src/TEST.java' AND line = 3
                            THEN 'finding:' WHEN is_summary THEN 'summary:' END || thread_ref
                FROM review_thread WHERE review_id = ? AND thread_ref <> 'TEST-prior' ORDER BY thread_ref
                """));
        assertEquals(List.of("TEST-inline"), rows("SELECT thread_ref FROM review_finding WHERE review_id = ?"));
        assertEquals(List.of("ReviewRequested", "ReviewCompleted"),
                rows("SELECT event_type FROM event_log WHERE stream_id = ? ORDER BY sequence"));
        assertPosted();
    }

    private void assertPosted() throws SQLException {
        assertEquals(List.of(URL), rows("""
                SELECT posted_review_url FROM review_status WHERE review_id = ? AND status = 'completed'
                  AND post_state = 'posted' AND retry_at IS NULL AND last_summary_comment_id = 'TEST-summary'
                  AND posted_verdict = 'APPROVE' AND posted_review_ref = 'TEST-review'
                """));
        assertTrue(stored(fixtureId).isEmpty());
        assertEquals(ReviewState.Status.COMPLETED, lifecycle.currentState(fixtureId).status());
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
