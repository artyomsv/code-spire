package dev.codespire.orchestrator.readmodel;

import io.quarkus.test.junit.QuarkusTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The end of a pull request that a read found, on the real tables: whole or not at all (artyomsv/code-spire#777). */
@QuarkusTest
class PullRequestEndIT {

    private static final String DETAIL = "merged, TEST-how";

    @Inject ReviewProjection projection;
    @Inject DataSource dataSource;

    private long pr;
    private String reviewId;

    @BeforeEach
    void anAnsweredReview() {
        pr = ReviewFixtures.newPr();
        reviewId = ReviewFixtures.reviewIdFor(pr);
        ReviewFixtures.seedCompletedReviewWithoutCharges(projection, pr);
        projection.setAnswering(reviewId, true);
    }

    private PullRequestEnd.Outcome end(long lastReport, String detail) {
        return projection.endPullRequest(new PullRequestEnd(reviewId, "MERGED", lastReport, detail));
    }

    /** The row as {@code state:answering:lines}, with the number of its close lines. */
    private String row() throws Exception {
        return read("SELECT pr_state || ':' || answering || ':' || (SELECT count(*) FROM review_event e"
                + " WHERE e.review_id = s.review_id AND e.type = 'PullRequestClosed') FROM review_status s"
                + " WHERE s.review_id = ?");
    }

    private String read(String sql) throws Exception {
        try (Connection c = dataSource.getConnection(); PreparedStatement statement = c.prepareStatement(sql)) {
            statement.setString(1, reviewId);
            try (ResultSet rows = statement.executeQuery()) {
                rows.next();
                return rows.getString(1);
            }
        }
    }

    @Test
    void theStateTheMarkAndTheLineAreWritten() throws Exception {
        assertEquals(PullRequestEnd.Outcome.ENDED, end(0, DETAIL));
        assertEquals("MERGED:false:1", row());
        assertEquals(DETAIL, read("SELECT detail FROM review_event WHERE review_id = ? AND type = 'PullRequestClosed'"));
    }

    /** A line the database refuses takes the state back with it, so the hourly check still finds the review open. */
    @Test
    void aFaultLeavesTheReviewOpen() throws Exception {
        assertThrows(IllegalStateException.class, () -> end(0, "TEST-" + (char) 0));
        assertEquals("OPEN:true:0", row());
    }

    @Test
    void anEndedReviewGetsNoSecondLine() throws Exception {
        end(0, DETAIL);
        assertEquals(PullRequestEnd.Outcome.ENDED_BEFORE, end(0, DETAIL));
        assertEquals("MERGED:false:1", row());
    }

    @Test
    void aNewerReportWins() throws Exception {
        projection.appendEvent(reviewId, "integration", PullRequestEnd.REPORT, "TEST-reopened");
        assertEquals(PullRequestEnd.Outcome.MOVED_ON, end(0, DETAIL));
        assertEquals("OPEN:true:0", row());
    }

    @Test
    void anArchivedReviewAndAMissingOneAreLeftAlone() throws Exception {
        projection.archiveReview(ReviewFixtures.WS, ReviewFixtures.REPO, pr);
        assertEquals(PullRequestEnd.Outcome.MOVED_ON, end(0, DETAIL));
        assertEquals("OPEN:false:0", row());
        assertEquals(PullRequestEnd.Outcome.MOVED_ON, projection.endPullRequest(
                new PullRequestEnd("TEST-no-such-review", "MERGED", 0, DETAIL)));
    }

    /**
     * Two real connections: a reopening holds the row, not committed, when the close starts. The close waits for the
     * lock and then sees the reopening's line, which a subquery of its locking statement would not.
     */
    @Test
    void aReopeningThatHoldsTheRowWins() throws Exception {
        CompletableFuture<PullRequestEnd.Outcome> closing;
        try (Connection reopening = dataSource.getConnection()) {
            reopening.setAutoCommit(false);
            try {
                EventLines.insert(reopening, new EventLine(reviewId, "integration", PullRequestEnd.REPORT,
                        "TEST-reopened", null, null));
                try (PreparedStatement open = reopening.prepareStatement(
                        "UPDATE review_status SET pr_state = 'OPEN' WHERE review_id = ?")) {
                    open.setString(1, reviewId);
                    open.executeUpdate();
                }
                closing = CompletableFuture.supplyAsync(() -> end(0, DETAIL));
                assertTrue(waitsForTheRow(), "the close waits for the reopening");
                reopening.commit();
            } finally {
                reopening.rollback();
                reopening.setAutoCommit(true);
            }
        }
        assertEquals(PullRequestEnd.Outcome.MOVED_ON, closing.get(30, TimeUnit.SECONDS));
        assertEquals("OPEN:true:0", row());
    }

    /** Whether the close's locking statement is blocked, polled for up to 10 s. */
    private boolean waitsForTheRow() throws Exception {
        for (int poll = 0; poll < 100; poll++) {
            try (Connection c = dataSource.getConnection(); PreparedStatement query = c.prepareStatement(
                    "SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' AND query LIKE ?")) {
                query.setString(1, "%FROM review_status%FOR UPDATE%");
                try (ResultSet rows = query.executeQuery()) {
                    if (rows.next() && rows.getLong(1) > 0) return true;
                }
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(100));
        }
        return false;
    }
}
