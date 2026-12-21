package dev.codespire.orchestrator.readmodel;

import dev.codespire.orchestrator.repository.BlockingRule;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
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

    /** What one review holds open, in the order the review counted it. */
    public record Snapshot(List<Open> open) {
        public Snapshot {
            open = List.copyOf(open);
        }

        /** The open findings the rule blocks on, in the order counted. */
        public List<Open> blocking() {
            return open.stream().filter(Open::blocking).toList();
        }
    }

    /** On the caller's connection, so a caller under the item lock reads the review as it is at that moment. */
    public Snapshot read(Connection c, String reviewId, BlockingRule rule) throws SQLException {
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
        return new Snapshot(open);
    }

    /** {@link #read(Connection, String, BlockingRule)} on a connection of its own. */
    public Snapshot read(String reviewId, BlockingRule rule) {
        try (Connection c = dataSource.getConnection()) {
            return read(c, reviewId, rule);
        } catch (SQLException e) {
            throw new IllegalStateException("Cannot read the open findings of a review", e);
        }
    }
}
