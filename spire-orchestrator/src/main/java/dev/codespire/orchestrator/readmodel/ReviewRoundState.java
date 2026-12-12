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
 * Where a review's round count starts and whether the round limit holds it (round-aware re-review slice 4, V138). Its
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
     * The target branch is recorded, and the round limit's hold and attention row are cleared.
     */
    public void resetRounds(String reviewId, String targetBranch) {
        update("""
                UPDATE review_status SET round_base = (SELECT count(*) FROM event_log
                                                        WHERE stream_id = ? AND event_type = ?),
                       round_target_branch = COALESCE(?, round_target_branch),
                       round_limit_head = NULL, round_limit_raised_at = NULL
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
     * The round limit held this head: the land gate waits on it, and the attention row is raised the first time since
     * the last reset.
     */
    public void markRoundLimit(String reviewId, String head) {
        update("""
                UPDATE review_status SET round_limit_head = ?,
                       round_limit_raised_at = COALESCE(round_limit_raised_at, now())
                 WHERE review_id = ?
                """, head, reviewId);
    }

    /**
     * Releases the round limit's hold: a round below the limit (the setting raised or turned off) posted its own verdict,
     * so the land gate and the attention row no longer wait for a person. A row with no hold is left untouched.
     */
    public void clearRoundLimit(String reviewId) {
        update("""
                UPDATE review_status SET round_limit_head = NULL, round_limit_raised_at = NULL
                 WHERE review_id = ? AND (round_limit_head IS NOT NULL OR round_limit_raised_at IS NOT NULL)
                """, reviewId);
    }

    /** Whether the round limit has held this pull request since the last reset: every later round is held too. */
    public boolean roundLimitRaised(String reviewId) {
        return readString("SELECT round_limit_raised_at::text FROM review_status WHERE review_id = ?", reviewId)
                .isPresent();
    }

    /** The head the last round limit hold was posted on, if any since the last reset. */
    public Optional<String> roundLimitHead(String reviewId) {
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
