package dev.codespire.orchestrator.readmodel;

import dev.codespire.contract.review.ReviewRound;
import dev.codespire.contract.review.Severity;
import dev.codespire.orchestrator.llm.ReviewRuns;
import dev.codespire.orchestrator.repository.BlockApprovalAt;
import dev.codespire.orchestrator.repository.BlockingRule;
import dev.codespire.orchestrator.repository.SeverityLadder;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.regex.Pattern;

/**
 * A review's reconciled open findings, counted for the list row, the detail page and the verdict decision, and
 * the rule a repository blocks approval with (V115, ADR-047, severity ladder).
 *
 * @param carriedOver how many of {@code open} came from a previous run rather than this one.
 *                    Split out because a bare total moving 1 -> 2 between rounds reads as a
 *                    regression the author caused, when it can equally be one new finding beside
 *                    one that was already open and simply never fixed.
 */
record OpenFindingCounts(int open, int openBlockers, int carriedOver, List<OpenFinding> openFindings) {

    /**
     * One open finding as it is counted: its place as stored ({@code path:line}, or a path alone), severity slug, and,
     * for a review fix (artyomsv/code-spire#623), its message and thread.
     */
    record Located(String loc, String slug, String msg, String threadRef) {

        Located(String loc, String slug) {
            this(loc, slug, null, null);
        }
    }

    /**
     * An open finding's file and severity, what a {@link BlockingRule} asks, the finding it was read from, and the key the
     * review tracks it by (thread or anchor), which a review fix matches later reviews with.
     */
    record OpenFinding(String path, Severity severity, Located source, String key) {

        private static final Pattern LINE = Pattern.compile(":\\d+$");

        /** A missing slug is INFO, which never blocks. */
        static OpenFinding of(String key, Located located) {
            return new OpenFinding(located.loc() == null ? null : LINE.matcher(located.loc()).replaceFirst(""),
                    located.slug() == null ? Severity.INFO : ReviewProjection.severityFromSlug(located.slug()), located, key);
        }
    }

    /**
     * Counts a review's open findings, keyed by anchor or thread.
     *
     * @param newlyRaised how many of the keys this run's own review call raised
     */
    static OpenFindingCounts of(Map<String, Located> openByKey, int newlyRaised) {
        // The stored slug back to a severity with the one reverse map; "critical" is BLOCKER and nothing else is.
        List<OpenFinding> findings = openByKey.entrySet().stream().map(e -> OpenFinding.of(e.getKey(), e.getValue())).toList();
        int blockers = (int) findings.stream().filter(f -> f.severity() == Severity.BLOCKER).count();
        return new OpenFindingCounts(openByKey.size(), blockers, openByKey.size() - newlyRaised, findings);
    }

    /** The open findings per severity, for the list row's badges; they sum to {@code open}. */
    SeverityCounts bySeverity() {
        return SeverityCounts.of(openFindings.stream().map(OpenFinding::severity).toList());
    }

    /** The open findings that hold the pull request under {@code rule}. */
    int blocking(BlockingRule rule) {
        return blockingFindings(rule).size();
    }

    /** The open findings that hold the pull request under {@code rule}, each once, in the order they were counted. */
    List<OpenFinding> blockingFindings(BlockingRule rule) {
        return openFindings.stream().filter(f -> rule.blocks(f.path(), f.severity())).toList();
    }

    /**
     * The rule the review's last posted verdict was decided with: its repository's "Block approval at" and severity
     * ladder, in the round counted from the review's posted reviews. {@code BLOCKER}, documents included, when its
     * repository is unknown; a round that cannot be read keeps the repository's level: the optional count never fails
     * the whole read.
     */
    static BlockingRule ruleOf(Connection c, String reviewId) throws SQLException {
        return postedRuleOf(c, reviewId).rule();
    }

    /** The rule of the last posted verdict, and its round: null when no review is posted, or its round cannot be read. */
    record PostedRule(BlockingRule rule, Integer round) {
    }

    /** {@link #ruleOf} with the round it was decided in. */
    static PostedRule postedRuleOf(Connection c, String reviewId) throws SQLException {
        Saved saved = saved(c, reviewId).orElse(null);
        if (saved == null) {
            return new PostedRule(BlockingRule.at(BlockApprovalAt.DEFAULT), null);
        }
        OptionalInt posted = postedReviews(c, reviewId);
        return new PostedRule(BlockingRule.of(saved.level(), posted.isEmpty() ? null : roundOf(saved.ladder(), posted.getAsInt())),
                posted.orElse(0) == 0 ? null : posted.getAsInt());
    }

    /**
     * {@link #ruleOf} for a caller that acts on what does not block: with no repository, or a round that cannot be read,
     * it throws instead of falling back to a rule the posted round may not have had (artyomsv/code-spire#655).
     */
    static BlockingRule provenRuleOf(Connection c, String reviewId) throws SQLException {
        Saved saved = saved(c, reviewId).orElseThrow(() -> new IllegalStateException("Review " + reviewId + " names no repository"));
        return BlockingRule.of(saved.level(), roundOf(saved.ladder(), countPosted(c, reviewId)));
    }

    /** Before the first post the page counts as round 1 does. */
    private static ReviewRound roundOf(SeverityLadder ladder, int posted) {
        return ladder.round(Math.max(1, posted));
    }

    /** What the review's repository saved: its level and its ladder. */
    private record Saved(BlockApprovalAt level, SeverityLadder ladder) {
    }

    /** Empty when the review names no repository. */
    private static Optional<Saved> saved(Connection c, String reviewId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT r.block_approval_at, " + SeverityLadder.COLUMNS
                + " FROM review_status s JOIN repository r ON r.id = s.repository_id WHERE s.review_id = ?")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(new Saved(BlockApprovalAt.valueOf(rs.getString(1)), SeverityLadder.of(rs, 2)))
                        : Optional.empty();
            }
        }
    }

    /** The posted reviews since the last reset; empty when they cannot be counted (a savepoint keeps the transaction). */
    private static OptionalInt postedReviews(Connection c, String reviewId) throws SQLException {
        java.sql.Savepoint before = c.getAutoCommit() ? null : c.setSavepoint();
        try {
            return OptionalInt.of(countPosted(c, reviewId));
        } catch (SQLException unreadable) {
            if (before != null) {
                c.rollback(before);
            }
            org.jboss.logging.Logger.getLogger(OpenFindingCounts.class).errorf(
                    "Could not count the posted reviews of %s (%s) -- showing the repository's level", reviewId,
                    unreadable.getSQLState());
            return OptionalInt.empty();
        }
    }

    private static int countPosted(Connection c, String reviewId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(ReviewRuns.POSTED_SINCE_RESET)) {
            ps.setString(1, reviewId);
            ps.setString(2, ReviewRuns.COMPLETED_EVENT);
            ps.setString(3, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? rs.getInt(1) : 0;
            }
        }
    }
}
