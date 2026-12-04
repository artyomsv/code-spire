package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.review.ReviewRunBinding;
import dev.codespire.orchestrator.factory.FactoryRunProjection;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The bell and review waits for CI (V121): a skipped review is finished, a review waiting for its checks is expected to
 * sit until CI finishes or the 60-minute timeout, and a check read that failed is said at once.
 */
@QuarkusTest
@TestSecurity(user = "test-admin", roles = {"spire-viewer", "spire-admin"})
class AttentionChecksWaitTest {

    private static final String STUCK = "REVIEW_STUCK";
    private static final String UNREADABLE = ChecksUnreadableAttentionRows.CODE;

    @Inject AttentionQueries queries;
    @Inject DataSource dataSource;
    @Inject FactoryRunProjection runs;

    private final String workspace = "TEST-" + UUID.randomUUID();

    @AfterEach
    void removeReviews() {
        sql("DELETE FROM factory_run WHERE workspace = ?", workspace);
        sql("DELETE FROM review_status WHERE workspace = ?", workspace);
    }

    @Test
    void anOldSkippedReviewIsNotStalled() {
        review(1, "skipped", "2 hours");
        assertTrue(rows(STUCK, 1).isEmpty());
    }

    @Test
    void aReviewWaitingThirtyMinutesForItsChecksIsNotStalled() {
        review(2, "waiting_for_checks", "30 minutes");
        assertTrue(rows(STUCK, 2).isEmpty());
    }

    /** Past the timeout, a missed sweep and the stuck limit, a wait has stopped moving. */
    @Test
    void aReviewWaitingPastTheTimeoutMarginIsStalled() {
        review(3, "waiting_for_checks", "3 hours");
        assertEquals(1, rows(STUCK, 3).size());
    }

    /** Still caught at the ordinary limit: only the waiting status gets the margin. */
    @Test
    void aReviewingReviewIsStalledAtTheOrdinaryLimit() {
        review(4, "reviewing", "30 minutes");
        assertEquals(1, rows(STUCK, 4).size());
    }

    /**
     * A harness review run may last up to its own wall clock, and the review row does not move while it runs: with its
     * run in flight inside that allowance plus 10 minutes, the review is not stalled (review quality increment 6c).
     */
    @Test
    void aReviewWithARunInFlightIsNotStalled() {
        String reviewId = review(8, "reviewing", "30 minutes");
        run(reviewId, "REVIEW", "running", "25 minutes", null, 1800L);
        assertTrue(rows(STUCK, 8).isEmpty());
    }

    /**
     * A finished run hides nothing, even one that would still be inside its allowance: a later round (a new head or a
     * same-head re-run) that stalls is reported (review of PR #495).
     */
    @Test
    void aFinishedRunInsideItsAllowanceDoesNotHideAStall() {
        String reviewId = review(9, "reviewing", "30 minutes");
        run(reviewId, "RECONCILE", "succeeded", "25 minutes", "20 minutes", 1800L);
        assertEquals(1, rows(STUCK, 9).size());
    }

    /** The wait is the run's own allowance, kept on its row: a 900 s run is waited for 25 minutes, not 40. */
    @Test
    void aRunInFlightPastItsOwnAllowanceDoesNotHideAStall() {
        String reviewId = review(10, "reviewing", "35 minutes");
        run(reviewId, "REVIEW", "running", "30 minutes", null, 900L);
        assertEquals(1, rows(STUCK, 10).size());
    }

    /** A run admitted before its row kept an allowance is waited for the default run worker cap, 1800 s. */
    @Test
    void aLegacyRunWithNoAllowanceIsWaitedForTheDefaultCap() {
        run(review(11, "reviewing", "30 minutes"), "REVIEW", "running", "25 minutes", null, null);
        run(review(12, "reviewing", "50 minutes"), "REVIEW", "running", "45 minutes", null, null);
        assertTrue(rows(STUCK, 11).isEmpty());
        assertEquals(1, rows(STUCK, 12).size());
    }

    /**
     * Through the real admission write: the row keeps the allowance its command was given, so the wait does not move
     * with the configuration a later process starts with.
     */
    @Test
    void theAdmittedRowKeepsItsAllowance() {
        String reviewId = review(13, "reviewing", "30 minutes");
        String runId = "run::github:" + workspace + "/TEST-REPO:review-" + UUID.randomUUID() + ":1";
        assertTrue(runs.queued(new FactoryRunProjection.QueuedRun(runId, "codex", "TEST-MODEL", "main", "a".repeat(40),
                "feature/test", "TEST-bot", null).asReviewFor(new ReviewRunBinding(reviewId,
                ReviewRunBinding.Kind.REVIEW, 13, "a".repeat(40), "TEST-slot-" + UUID.randomUUID(), 1))
                .withWallClock(900), null, null));

        sql("UPDATE factory_run SET started_at = now() - interval '20 minutes' WHERE run_id = ?", runId);
        assertTrue(rows(STUCK, 13).isEmpty(), "inside 900 s plus 10 minutes");
        sql("UPDATE factory_run SET started_at = now() - interval '30 minutes' WHERE run_id = ?", runId);
        assertEquals(1, rows(STUCK, 13).size(), "past 900 s plus 10 minutes");
    }

    /**
     * Two rounds of one review, as a new head or a same-head re-run leaves them: the earlier run finished inside its
     * allowance, the current one is in flight with its own. Only the current run holds the wait; when it ends too,
     * the stalled review is reported (review of PR #495).
     */
    @Test
    void onlyTheCurrentRoundsRunInFlightHoldsTheWait() {
        String reviewId = review(14, "reviewing", "40 minutes");
        run(reviewId, "REVIEW", "succeeded", "35 minutes", "30 minutes", 1800L);
        String current = run(reviewId, "RECONCILE", "running", "20 minutes", null, 900L);
        assertEquals(List.of(), stuckSubjects(14));

        sql("UPDATE factory_run SET status = 'succeeded', ended_at = now() WHERE run_id = ?", current);
        assertEquals(List.of(workspace + "/TEST-REPO#14"), stuckSubjects(14));
    }

    /**
     * A row re-armed after a failed send keeps the larger wall clock of the two commands: either may be the one that
     * runs, so the wait covers the longer, whichever way the configuration moved (review of PR #495).
     */
    @Test
    void aReArmedRowKeepsTheLargerWallClock() {
        assertEquals(1800L, reArmed(900, 1800), "a raised configuration: the re-armed command may run");
        assertEquals(1800L, reArmed(1800, 900), "a lowered one: the first command may still run");
    }

    private long reArmed(long first, long second) {
        String reviewId = review(15 + first, "reviewing", "1 minute");
        String runId = "run::github:" + workspace + "/TEST-REPO:review-" + UUID.randomUUID() + ":1";
        ReviewRunBinding call = new ReviewRunBinding(reviewId, ReviewRunBinding.Kind.REVIEW, 15, "a".repeat(40),
                "TEST-slot-" + UUID.randomUUID(), 1);
        FactoryRunProjection.QueuedRun row = new FactoryRunProjection.QueuedRun(runId, "codex", "TEST-MODEL", "main",
                "a".repeat(40), "feature/test", "TEST-bot", null).asReviewFor(call);
        assertTrue(runs.queued(row.withWallClock(first), null, null));
        sql("UPDATE factory_run SET status = 'failed', failure_cause = 'DISPATCH_FAILED', ended_at = now()"
                + " WHERE run_id = ?", runId);
        assertTrue(runs.queued(row.withWallClock(second), null, null), "the failed send is re-armed");
        try (Connection c = dataSource.getConnection();
             PreparedStatement s = c.prepareStatement("SELECT wall_clock_seconds FROM factory_run WHERE run_id = ?")) {
            s.setString(1, runId);
            try (java.sql.ResultSet rs = s.executeQuery()) {
                assertTrue(rs.next());
                return rs.getLong(1);
            }
        } catch (SQLException e) {
            throw new IllegalStateException(e);
        }
    }

    private List<String> stuckSubjects(long pr) {
        String subject = workspace + "/TEST-REPO#" + pr;
        return queries.collect().stream().filter(v -> STUCK.equals(v.code()) && subject.equals(v.subject()))
                .map(AttentionView::subject).toList();
    }

    @Test
    void aWaitWhoseChecksCouldNotBeReadRaisesAWarningWithTheReason() {
        String reviewId = review(5, "waiting_for_checks", "1 minute");
        wait(reviewId, "waiting", "HTTP 403");
        List<AttentionView> rows = rows(UNREADABLE, 5);
        assertEquals(1, rows.size(), rows.toString());
        assertEquals(AttentionView.Severity.WARNING, rows.getFirst().severity());
        assertTrue(rows.getFirst().message().contains("(HTTP 403)"), rows.getFirst().message());
    }

    @Test
    void aWaitWhoseLastReadAnsweredOrThatEndedRaisesNothing() {
        wait(review(6, "waiting_for_checks", "1 minute"), "waiting", null);
        wait(review(7, "reviewing", "1 minute"), "timed_out", "HTTP 403");
        assertTrue(rows(UNREADABLE, 6).isEmpty());
        assertTrue(rows(UNREADABLE, 7).isEmpty());
    }

    private List<AttentionView> rows(String code, long pr) {
        String subject = workspace + "/TEST-REPO#" + pr;
        return queries.collect().stream().filter(v -> code.equals(v.code()) && subject.equals(v.subject())).toList();
    }

    private String review(long pr, String status, String age) {
        String reviewId = "github:" + workspace + "/TEST-REPO#" + pr;
        sql("INSERT INTO review_status (review_id, workspace, slug, pr_id, status, pr_state, created_at, updated_at)"
                + " VALUES (?, ?, 'TEST-REPO', ?, ?, 'OPEN', now() - ?::interval, now() - ?::interval)",
                reviewId, workspace, pr, status, age, age);
        return reviewId;
    }

    /** A review run row started {@code age} ago, ended {@code endedAge} ago or still in flight (null); its run id. */
    private String run(String reviewId, String kind, String status, String age, String endedAge, Long allowance) {
        String runId = "TEST-run-" + UUID.randomUUID();
        sql("INSERT INTO factory_run (run_id, provider_type, workspace, slug, subject, attempt, status, harness, model,"
                + " base_branch, base_commit, branch, kind, review_id, review_call_slot, review_pr_id, review_round,"
                + " started_at, ended_at, wall_clock_seconds) VALUES (?, 'github', ?, 'TEST-REPO', 'TEST-SUBJECT', 1,"
                + " ?, 'codex', 'TEST-MODEL', 'main', 'TESTSHA0', 'spire/TEST-SUBJECT', ?, ?, ?, 1, 1,"
                + " now() - ?::interval, now() - CAST(? AS interval), ?)",
                runId, workspace, status, kind, reviewId, "TEST-slot-" + UUID.randomUUID(), age, endedAge, allowance);
        return runId;
    }

    private void wait(String reviewId, String state, String readFailure) {
        sql("INSERT INTO review_checks_wait (review_id, repository_id, head_commit, round, untrusted, state,"
                + " waiting_since, next_read_at, read_failure) VALUES (?, ?, 'TEST-head', 1, false, ?, now(), now(), ?)",
                reviewId, UUID.randomUUID(), state, readFailure);
    }

    private void sql(String statement, Object... parameters) {
        try (Connection c = dataSource.getConnection(); PreparedStatement s = c.prepareStatement(statement)) {
            for (int i = 0; i < parameters.length; i++) s.setObject(i + 1, parameters[i]);
            s.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("setup failed: " + statement, e);
        }
    }
}
