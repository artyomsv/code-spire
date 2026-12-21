package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.repository.BlockingRule;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import io.quarkus.narayana.jta.QuarkusTransaction;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import javax.sql.DataSource;

/**
 * What a review holds open, as a review fix reads it (artyomsv/code-spire#623): every open finding with the key the review
 * tracks it by, and whether the repository's rule blocks on it. One read of one review row, so the blocking findings and
 * the rest can never come from two different results of the review. The messages may quote source: never log them.
 */
@ApplicationScoped
public class ReviewFixFindings {
    @Inject DataSource dataSource;
    @Inject ReviewProjection reviews;

    /**
     * One open finding: the key the review tracks it by (its thread, or its anchor), severity slug, place, message, thread
     * reference, and whether the rule blocks on it.
     */
    public record Open(String key, String sev, String loc, String msg, String threadRef, boolean blocking) {}

    /** The run whose review was posted and completed on the row read: its head and run token. */
    public record Posted(String head, String runToken) {}

    /**
     * What one review holds open, in the order the review counted it, and the posted run it belongs to (null when the row
     * held no completed, posted, whole review then).
     */
    public record Snapshot(List<Open> open, Posted posted) {
        public Snapshot {
            open = List.copyOf(open);
        }

        public Snapshot(List<Open> open) {
            this(open, null);
        }

        /**
         * Whether these findings are the posted review of {@code head} by the run {@code runToken} names: a run that
         * started since (a re-run of the head, a new head) has another token, and its findings are never taken for it.
         */
        public boolean postedAt(String head, String runToken) {
            return posted != null && posted.head().equals(head) && Objects.equals(posted.runToken(), runToken);
        }

        /** The open findings the rule blocks on, in the order counted. */
        public List<Open> blocking() {
            return open.stream().filter(Open::blocking).toList();
        }
    }

    /**
     * On the caller's connection, in its transaction: the row is locked for share first, so the run it names and the
     * findings read after are one version of the review.
     */
    public Snapshot read(Connection c, String reviewId, BlockingRule rule) throws SQLException {
        Posted posted;
        try (PreparedStatement ps = c.prepareStatement("SELECT status, degraded, commit_sha, last_posted_commit, run_token"
                + " FROM review_status WHERE review_id = ? FOR SHARE")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return new Snapshot(List.of());
                }
                String head = rs.getString("commit_sha");
                posted = "completed".equals(rs.getString("status")) && !rs.getBoolean("degraded") && head != null
                        && head.equals(rs.getString("last_posted_commit")) ? new Posted(head, rs.getString("run_token")) : null;
            }
        }
        ReviewProjection.ReviewRow row = reviews.loadRow(c, reviewId);
        if (row == null) {
            return new Snapshot(List.of());
        }
        List<Open> open = new ArrayList<>();
        for (OpenFindingCounts.OpenFinding finding : reviews.openCounts(row).openFindings()) {
            OpenFindingCounts.Located source = finding.source();
            open.add(new Open(finding.key(), source.slug(), source.loc(), source.msg(), source.threadRef(),
                    rule.blocks(finding.path(), finding.severity())));
        }
        return new Snapshot(open, posted);
    }

    /** {@link #read(Connection, String, BlockingRule)} in a transaction of its own, which holds the row's lock. */
    public Snapshot read(String reviewId, BlockingRule rule) {
        return QuarkusTransaction.requiringNew().call(() -> {
            try (Connection c = dataSource.getConnection()) {
                return read(c, reviewId, rule);
            } catch (SQLException e) {
                throw new IllegalStateException("Cannot read the open findings of a review", e);
            }
        });
    }
}
