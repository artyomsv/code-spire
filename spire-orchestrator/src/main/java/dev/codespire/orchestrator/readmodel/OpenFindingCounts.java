package dev.codespire.orchestrator.readmodel;

import dev.codespire.contract.review.Severity;
import dev.codespire.contract.review.ReviewRound;
import dev.codespire.orchestrator.llm.ReviewRuns;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import dev.codespire.orchestrator.settings.ReviewRoundLimit;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;

/**
 * A review's reconciled open findings, counted for the list row, the detail page and the verdict decision, and
 * the level a repository blocks approval at (V115, ADR-047).
 *
 * @param carriedOver how many of {@code open} came from a previous run rather than this one.
 *                    Split out because a bare total moving 1 -> 2 between rounds reads as a
 *                    regression the author caused, when it can equally be one new finding beside
 *                    one that was already open and simply never fixed.
 */
record OpenFindingCounts(int open, int openBlockers, int carriedOver, List<Severity> openSeverities) {

    /**
     * Counts a review's open findings from their severity slugs, keyed by anchor or thread.
     *
     * @param newlyRaised how many of the keys this run's own review call raised
     */
    static OpenFindingCounts of(Map<String, String> openSevByKey, int newlyRaised) {
        int blockers = (int) openSevByKey.values().stream().filter("critical"::equals).count();
        // The stored slug back to a severity with the one reverse map; "critical" is BLOCKER and nothing else is,
        // so the count at BLOCKER is exactly `blockers`. A missing slug is INFO, which never blocks.
        List<Severity> severities = openSevByKey.values().stream()
                .map(slug -> slug == null ? Severity.INFO : ReviewProjection.severityFromSlug(slug)).toList();
        return new OpenFindingCounts(openSevByKey.size(), blockers, openSevByKey.size() - newlyRaised, severities);
    }

    /** The open findings per severity, for the list row's badges; they sum to {@code open}. */
    SeverityCounts bySeverity() {
        return SeverityCounts.of(openSeverities);
    }

    /** The open findings a repository blocking at {@code level} counts; BLOCKER is {@code openBlockers}. */
    int atOrAbove(BlockApprovalAt level) {
        return (int) openSeverities.stream().filter(level::blocks).count();
    }

    /**
     * The level the review's last posted verdict was decided at: its repository's "Block approval at", raised to Major
     * from the repository's "Only Major and above block from round" (V134, round-aware re-review), counted from the
     * review's posted reviews. {@code BLOCKER} when its repository is unknown. Only a Minor level reads the round, and
     * a round that cannot be read keeps the repository's level: the optional count never fails the whole read.
     */
    static BlockApprovalAt levelOf(Connection c, String reviewId) throws SQLException {
        BlockApprovalAt level;
        RoundSettings settings;
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT r.block_approval_at, r.major_blocks_from_round,
                       (SELECT value FROM app_setting WHERE key = ?)
                  FROM review_status s JOIN repository r ON r.id = s.repository_id
                 WHERE s.review_id = ?
                """)) {
            ps.setString(1, ReviewRoundLimit.KEY);
            ps.setString(2, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return BlockApprovalAt.DEFAULT;
                }
                level = BlockApprovalAt.valueOf(rs.getString(1));
                String limit = rs.getString(3);
                settings = new RoundSettings(rs.getInt(2),
                        limit == null ? ReviewRound.DEFAULT_LIMIT : ReviewRoundLimit.ofStored(limit));
            }
        }
        return level == BlockApprovalAt.MINOR ? level.in(lastPostedRound(c, reviewId, settings)) : level;
    }

    /** The repository's threshold and the deployment's round limit (slice 4), read with the level. */
    private record RoundSettings(int threshold, int roundLimit) {
    }

    /** The round of the last posted review; null when the count cannot be read (a savepoint keeps the transaction). */
    private static ReviewRound lastPostedRound(Connection c, String reviewId, RoundSettings settings)
            throws SQLException {
        java.sql.Savepoint before = c.getAutoCommit() ? null : c.setSavepoint();
        try (PreparedStatement ps = c.prepareStatement(ReviewRuns.POSTED_SINCE_RESET)) {
            ps.setString(1, reviewId);
            ps.setString(2, ReviewRuns.COMPLETED_EVENT);
            ps.setString(3, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                return new ReviewRound(Math.max(1, rs.next() ? rs.getInt(1) : 0), settings.threshold(),
                        settings.roundLimit());
            }
        } catch (SQLException unreadable) {
            if (before != null) {
                c.rollback(before);
            }
            org.jboss.logging.Logger.getLogger(OpenFindingCounts.class).errorf(
                    "Could not count the posted reviews of %s (%s) -- showing the repository's level", reviewId,
                    unreadable.getSQLState());
            return null;
        }
    }
}
