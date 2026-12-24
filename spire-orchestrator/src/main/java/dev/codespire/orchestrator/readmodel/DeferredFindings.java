package dev.codespire.orchestrator.readmodel;

import dev.codespire.contract.event.IntegrationEvent.ReviewGenerated;
import dev.codespire.contract.review.Finding;
import dev.codespire.contract.review.Severity;
import dev.codespire.encryption.EncryptionService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Savepoint;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The findings a round did not post ({@code review_deferred_finding}, severity ladder): kept for the review page, never
 * counted as open and never reconciled. A failed write or read is logged and changes nothing about the review.
 */
@ApplicationScoped
public class DeferredFindings {

    private static final Logger LOG = Logger.getLogger(DeferredFindings.class);

    @Inject
    DataSource dataSource;

    @Inject
    EncryptionService encryption;

    /** The run the findings come from. */
    public record Round(String reviewId, int number, String commit) {
    }

    /** One finding that was not posted. */
    public record DeferredFinding(int round, String commit, String path, int line, Severity severity, String message) {
    }

    /** Stores what a review's round {@code number} did not post; a redelivery replaces its own rows. */
    public void record(ReviewGenerated generated, int number, List<Finding> findings) {
        replaceRound(new Round(generated.reviewId(), number, generated.commit()), findings);
    }

    /** Stores {@code findings} as the round's, replacing what an earlier delivery of it stored. */
    public void replaceRound(Round round, List<Finding> findings) {
        if (round.number() <= 0) {
            LOG.warnf("Not storing the deferred findings of %s: its round could not be read", round.reviewId());
            return;
        }
        try (Connection c = dataSource.getConnection()) {
            boolean previousAutoCommit = c.getAutoCommit();
            c.setAutoCommit(false);
            try {
                delete(c, round);
                insert(c, round, findings);
                c.commit();
            } catch (SQLException | RuntimeException e) { // an encryption fault too: the old rows stay
                c.rollback();
                throw e;
            } finally {
                c.setAutoCommit(previousAutoCommit);
            }
        } catch (SQLException | RuntimeException e) { // only the page needs them, so the review is posted without
            LOG.errorf(e, "Could not store the deferred findings of %s round %d", round.reviewId(), round.number());
        }
    }

    private static void delete(Connection c, Round round) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "DELETE FROM review_deferred_finding WHERE review_id = ? AND round = ?")) {
            ps.setString(1, round.reviewId());
            ps.setInt(2, round.number());
            ps.executeUpdate();
        }
    }

    private void insert(Connection c, Round round, List<Finding> findings) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO review_deferred_finding (review_id, round, commit_sha, path, start_line, end_line, severity,
                                                     category, message)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            for (Finding finding : findings) {
                if (finding.path() == null || finding.range() == null) {
                    continue;
                }
                ps.setString(1, round.reviewId());
                ps.setInt(2, round.number());
                ps.setString(3, round.commit() == null ? "" : round.commit());
                ps.setString(4, finding.path());
                ps.setInt(5, finding.range().startLine());
                ps.setInt(6, finding.range().endLine());
                ps.setString(7, finding.severity().name());
                FindingRows.setNullable(ps, 8, finding.category() == null ? null : finding.category().name());
                FindingRows.setNullable(ps, 9, FindingRows.encrypted(encryption, finding.message(), round.reviewId()));
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }

    /** Every readable deferred finding of a review, the newest round first; empty when the read fails. */
    public List<DeferredFinding> of(String reviewId) {
        try (Connection c = dataSource.getConnection()) {
            return of(c, reviewId);
        } catch (SQLException | RuntimeException e) { // the page shows the rest of the review without them
            LOG.errorf(e, "Could not read the deferred findings of %s", reviewId);
            return List.of();
        }
    }

    /**
     * {@link #of(String)} on the caller's connection, empty too when the read fails. A savepoint keeps the caller's
     * transaction usable after a failed statement.
     */
    List<DeferredFinding> readableOf(Connection c, String reviewId) throws SQLException {
        Savepoint before = c.getAutoCommit() ? null : c.setSavepoint();
        try {
            return of(c, reviewId);
        } catch (SQLException | RuntimeException e) { // a failed statement never hides the findings that block
            if (before != null) {
                c.rollback(before);
            }
            LOG.errorf(e, "Could not read the deferred findings of %s", reviewId);
            return List.of();
        }
    }

    private List<DeferredFinding> of(Connection c, String reviewId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT round, commit_sha, path, start_line, severity, message FROM review_deferred_finding
                 WHERE review_id = ? ORDER BY round DESC, id
                """)) {
            ps.setString(1, reviewId);
            List<DeferredFinding> found = new ArrayList<>();
            try (ResultSet rows = ps.executeQuery()) {
                while (rows.next()) {
                    readable(rows, reviewId).ifPresent(found::add);
                }
            }
            return found;
        }
    }

    /** The row's finding; empty when its text or severity cannot be decoded, so one damaged row hides no other. */
    private Optional<DeferredFinding> readable(ResultSet row, String reviewId) throws SQLException {
        int round = row.getInt(1);
        try {
            return Optional.of(new DeferredFinding(round, row.getString(2), row.getString(3), row.getInt(4),
                    Severity.valueOf(row.getString(5)), message(row.getString(6), reviewId)));
        } catch (RuntimeException e) {
            LOG.errorf(e, "Could not decode a deferred finding of %s round %d", reviewId, round);
            return Optional.empty();
        }
    }

    /** The same findings as the review page shows them. */
    List<ReviewDetail.DeferredFindingView> viewsOf(String reviewId) {
        return of(reviewId).stream().map(f -> new ReviewDetail.DeferredFindingView(f.round(), f.commit(), f.path(),
                f.line(), ReviewProjection.severitySlug(f.severity()), f.message())).toList();
    }

    private String message(String stored, String reviewId) {
        return stored == null ? "" : encryption.decryptString(stored, reviewId);
    }
}
