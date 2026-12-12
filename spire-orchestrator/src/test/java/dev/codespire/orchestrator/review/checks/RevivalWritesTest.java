package dev.codespire.orchestrator.review.checks;

import dev.codespire.contract.command.ActionCommand.LabelChecksFailed;
import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * The two database writes a revival depends on, against the real schema: the worker claims cleared for the revived
 * head only, and a skip's status fenced to the run it ended, so a late skip never hides a revived round.
 */
@QuarkusTest
class RevivalWritesTest {

    private static final String HEAD = "a".repeat(40);
    private static final String OTHER_HEAD = "b".repeat(40);
    /** A conversation receipt's slot: a thread, never a commit. */
    private static final String THREAD_SLOT = "TEST-thread-41";

    @Inject RevivedHeadClaims claims;
    @Inject SkippedStatus skippedStatus;
    @Inject RevivalHeader header;
    @Inject DataSource dataSource;

    private final String workspace = "TEST-" + UUID.randomUUID();
    private final String reviewId = "github:" + workspace + "/TEST-repo#7";

    /** The worker's table, which only the review worker's migration makes; the same shape RerunKeepsLabelReceiptsTest creates. */
    @BeforeEach
    void createWorkerTable() throws SQLException {
        try (Connection c = dataSource.getConnection(); Statement st = c.createStatement()) {
            st.execute("CREATE SCHEMA IF NOT EXISTS worker");
            st.execute("CREATE TABLE IF NOT EXISTS worker.comment_idempotency ("
                    + "review_id text NOT NULL, commit text NOT NULL, anchor_key text NOT NULL, "
                    + "comment_id text, posted_at timestamptz, created_at timestamptz DEFAULT now(), "
                    + "PRIMARY KEY (review_id, commit, anchor_key))");
        }
    }

    @AfterEach
    void remove() throws SQLException {
        execute("DELETE FROM worker.comment_idempotency WHERE review_id = ?", reviewId);
        execute("DELETE FROM review_status WHERE workspace = ?", workspace);
        execute("DELETE FROM event_log WHERE stream_id = ?", reviewId);
    }

    @Test
    void aRevivalClearsOnlyTheRevivedHeadsReviewClaims() throws SQLException {
        String receipt = LabelChecksFailed.RECEIPT_PREFIX + 1;
        claim(HEAD, "LLM");
        claim(HEAD, receipt);
        claim(OTHER_HEAD, "LLM");
        claim(THREAD_SLOT, "followup:TEST-comment");
        claims.clear(reviewId, HEAD);
        assertEquals(List.of(HEAD + "|" + receipt, OTHER_HEAD + "|LLM", THREAD_SLOT + "|followup:TEST-comment"),
                claimsLeft());
    }

    /** Round 1 was skipped (sequence 2) and revived (sequence 3): the late skip leaves round 2's header alone. */
    @Test
    void aLateSkipOfAnEarlierRoundLeavesTheRevivedRoundsStatus() throws SQLException {
        seedHeader(2, "reviewing");
        event(1, "ReviewRequested");
        event(2, "ReviewCancelled");
        event(3, "ReviewRequested");
        skippedStatus.project(reviewId, 2);
        assertEquals("reviewing", status());
    }

    @Test
    void aSkipOfTheCurrentRoundIsProjectedSkipped() throws SQLException {
        seedHeader(1, ChecksWaitStatus.WAITING);
        event(1, "ReviewRequested");
        event(2, "ReviewCancelled");
        skippedStatus.project(reviewId, 2);
        assertEquals(ChecksWaitStatus.SKIPPED, status());
    }

    /**
     * A redelivered event of an earlier head left that head on the header; the revived round writes its own head with
     * its round, token and note, once: a second write for the same round changes nothing.
     */
    @Test
    void aRevivedRoundsHeaderNamesItsHeadOnce() throws SQLException {
        seedHeader(1, ChecksWaitStatus.SKIPPED);
        execute("UPDATE review_status SET commit_sha = ?, run_token = 'TEST-token-1', attempt = 3 WHERE review_id = ?", OTHER_HEAD,
                reviewId);
        header.start(new RevivalHeader.Round(reviewId, HEAD, 2), SkippedRunRevival.NOTE);
        assertEquals(1, attempt(), "a new round gets the quick retries in full");
        assertEquals("reviewing|" + HEAD + "|2|true|" + SkippedRunRevival.NOTE, headerRow());
        header.start(new RevivalHeader.Round(reviewId, OTHER_HEAD, 2), "TEST-second");
        assertEquals("reviewing|" + HEAD + "|2|true|" + SkippedRunRevival.NOTE, headerRow(), "once per round");
    }

    private int attempt() throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT attempt FROM review_status WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getInt(1);
            }
        }
    }

    /** {@code status|commit|run_round|token replaced|note}. */
    private String headerRow() throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT status, commit_sha, run_round, run_token <> 'TEST-token-1', note FROM review_status"
                        + " WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1) + "|" + rs.getString(2) + "|" + rs.getInt(3) + "|" + rs.getBoolean(4) + "|"
                        + rs.getString(5);
            }
        }
    }

    private void seedHeader(int runRound, String status) throws SQLException {
        execute("INSERT INTO review_status (review_id, workspace, slug, pr_id, status, run_round)"
                + " VALUES (?, ?, 'TEST-repo', 7, ?, ?)", reviewId, workspace, status, runRound);
    }

    private void event(long sequence, String type) throws SQLException {
        execute("INSERT INTO event_log (event_id, stream_id, sequence, event_type, payload, occurred_at)"
                + " VALUES (?, ?, ?, ?, '\\x7b7d'::bytea, now())", UUID.randomUUID(), reviewId, sequence, type);
    }

    private String status() throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT status FROM review_status WHERE review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                rs.next();
                return rs.getString(1);
            }
        }
    }

    private void claim(String slot, String anchorKey) throws SQLException {
        execute("INSERT INTO worker.comment_idempotency (review_id, commit, anchor_key) VALUES (?, ?, ?)",
                reviewId, slot, anchorKey);
    }

    private List<String> claimsLeft() throws SQLException {
        List<String> left = new ArrayList<>();
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT commit, anchor_key FROM worker.comment_idempotency WHERE review_id = ? ORDER BY commit, anchor_key")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) left.add(rs.getString(1) + "|" + rs.getString(2));
            }
        }
        return left;
    }

    private void execute(String sql, Object... parameters) throws SQLException {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < parameters.length; i++) ps.setObject(i + 1, parameters[i]);
            ps.executeUpdate();
        }
    }
}
