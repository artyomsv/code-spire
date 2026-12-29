package dev.codespire.orchestrator.readmodel;

import dev.codespire.contract.event.IntegrationEvent.CommentsPosted;
import dev.codespire.contract.event.IntegrationEvent.CommentsPosted.PostedInline;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import org.jboss.logging.Logger;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * The finding of each thread that a late post of an earlier run opened. {@link FindingProjection#recordThreadRefs} takes the
 * newest finding of the line, which is the current round's when both rounds reported the same line: replies in the older
 * thread would then speak about the newer finding, and the newer thread would get the older one.
 */
@ApplicationScoped
public class EarlierPostThreads {

    private static final Logger LOG = Logger.getLogger(EarlierPostThreads.class);

    // The post names no round. So: a finding before the current round, and only when a single round has one that waits for
    // its thread. With two such rounds nobody can tell which; the thread then stays a conversation with no finding.
    private static final String ATTACH = """
            UPDATE review_finding SET thread_ref = ?
             WHERE id = (SELECT max(id) FROM review_finding
                          WHERE review_id = ? AND path = ? AND start_line = ? AND thread_ref IS NULL AND round < ?
                         HAVING count(DISTINCT round) = 1)
               AND NOT EXISTS (SELECT 1 FROM review_finding WHERE review_id = ? AND thread_ref = ?)
            """;

    @Inject
    DataSource dataSource;

    /** Attaches the threads of {@code posted} to findings of a round before {@code currentRound}; best effort, as there. */
    public void attach(CommentsPosted posted, int currentRound) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(ATTACH)) {
            for (PostedInline entry : posted.inline()) {
                if (entry.line() <= 0 || entry.path() == null || entry.threadRef() == null) continue;
                ps.setString(1, entry.threadRef());
                ps.setString(2, posted.reviewId());
                ps.setString(3, entry.path());
                ps.setInt(4, entry.line());
                ps.setInt(5, currentRound);
                ps.setString(6, posted.reviewId());
                ps.setString(7, entry.threadRef());
                ps.addBatch();
            }
            ps.executeBatch();
        } catch (SQLException e) {
            LOG.warnf(e, "Could not attach the threads of an earlier run's post for %s", posted.reviewId());
        }
    }
}
