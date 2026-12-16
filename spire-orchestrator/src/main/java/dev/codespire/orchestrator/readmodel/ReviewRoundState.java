package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.llm.ReviewRuns;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;

/**
 * Where a review's round count starts and which target branch it belongs to (round-aware re-review slice 4, V138). Its
 * own bean rather than more methods on {@link ReviewProjection}: the sagas' hand-written fakes subclass the projection,
 * and a method they do not override opens a real database from a unit test (CLAUDE.md).
 */
@ApplicationScoped
public class ReviewRoundState {

    @Inject
    DataSource dataSource;

    /**
     * Starts the round count again (Re-run as full review, a retarget): the next posted review is round 1. The count is
     * taken now, in the same statement, so a review posted between a read and the write is never lost or counted twice.
     * The target branch is recorded, and an older worker's hold on a head is cleared.
     */
    public void resetRounds(String reviewId, String targetBranch) {
        update("""
                UPDATE review_status SET round_base = (SELECT count(*) FROM event_log
                                                        WHERE stream_id = ? AND event_type = ?),
                       round_target_branch = COALESCE(?, round_target_branch),
                       round_limit_head = NULL
                 WHERE review_id = ?
                """, reviewId, ReviewRuns.COMPLETED_EVENT, targetBranch, reviewId);
    }

    /** Records the branch the round count belongs to, the first time a run is admitted; never replaces one. */
    public void recordTargetBranch(String reviewId, String targetBranch) {
        update("UPDATE review_status SET round_target_branch = ? WHERE review_id = ? AND round_target_branch IS NULL",
                targetBranch, reviewId);
    }

    /** The branch the round count belongs to; empty before the first admitted run (or a row from before V138). */
    public Optional<String> targetBranchOf(String reviewId) {
        return readString("SELECT round_target_branch FROM review_status WHERE review_id = ?", reviewId);
    }

    /**
     * For one release (docs/superpowers/specs/2026-12-16-round-limit-blockers-and-majors-design.md §4): a result from a
     * review worker from before 2026-12-16 listed Majors it did not post, and its post was held as a Comment. The land
     * gate waits on this head, as it did for the round limit's hold, so a factory item never lands over Majors nobody saw.
     */
    public void markOlderWorkerHold(String reviewId, String head) {
        update("UPDATE review_status SET round_limit_head = ? WHERE review_id = ?", head, reviewId);
    }

    /** Clears an older worker's hold: a later post was decided without one. A row with none is left untouched. */
    public void clearOlderWorkerHold(String reviewId) {
        update("UPDATE review_status SET round_limit_head = NULL WHERE review_id = ? AND round_limit_head IS NOT NULL",
                reviewId);
    }

    /** The head an older worker's held post was made on, if any since it was last cleared. */
    public Optional<String> olderWorkerHoldHead(String reviewId) {
        return readString("SELECT round_limit_head FROM review_status WHERE review_id = ?", reviewId);
    }

    private void update(String sql, String... values) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                ps.setString(i + 1, values[i]);
            }
            ps.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to write the round state of " + values[values.length - 1], e);
        }
    }

    private Optional<String> readString(String sql, String reviewId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.ofNullable(rs.getString(1)) : Optional.empty();
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read the round state of " + reviewId, e);
        }
    }
}
