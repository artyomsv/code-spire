package dev.codespire.orchestrator.attention;

import dev.codespire.contract.attention.AttentionView;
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
     * A harness review run may last up to the ceiling, and the review row does not move while it runs: with its run
     * still in flight, the review is not stalled (review quality increment 6c).
     */
    @Test
    void aReviewWithARunInFlightIsNotStalled() {
        String reviewId = review(8, "reviewing", "30 minutes");
        run(reviewId, "REVIEW", "running", "25 minutes", false);
        assertTrue(rows(STUCK, 8).isEmpty());
    }

    /** A finished run hides nothing: a later round that stalls is reported (review of PR #495). */
    @Test
    void aFinishedRunDoesNotHideAStall() {
        String reviewId = review(9, "reviewing", "30 minutes");
        run(reviewId, "RECONCILE", "succeeded", "40 minutes", true);
        assertEquals(1, rows(STUCK, 9).size());
    }

    /** A run in flight past the ceiling and its margin is not a reason to wait any more. */
    @Test
    void aRunInFlightPastTheCeilingDoesNotHideAStall() {
        String reviewId = review(10, "reviewing", "2 hours");
        run(reviewId, "REVIEW", "running", "2 hours", false);
        assertEquals(1, rows(STUCK, 10).size());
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

    private void run(String reviewId, String kind, String status, String age, boolean ended) {
        sql("INSERT INTO factory_run (run_id, provider_type, workspace, slug, subject, attempt, status, harness, model,"
                + " base_branch, base_commit, branch, kind, review_id, review_call_slot, review_pr_id, review_round,"
                + " started_at, ended_at) VALUES (?, 'github', ?, 'TEST-REPO', 'TEST-SUBJECT', 1, ?, 'codex',"
                + " 'TEST-MODEL', 'main', 'TESTSHA0', 'spire/TEST-SUBJECT', ?, ?, ?, 1, 1,"
                + " now() - ?::interval, " + (ended ? "now()" : "NULL") + ")",
                "TEST-run-" + UUID.randomUUID(), workspace, status, kind, reviewId, "TEST-slot-" + UUID.randomUUID(), age);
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
