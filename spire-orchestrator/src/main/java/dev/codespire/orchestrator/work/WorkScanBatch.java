package dev.codespire.orchestrator.work;

import dev.codespire.worksource.WorkIssueLocation;
import dev.codespire.worksource.WorkIssueRef;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.net.URI;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import javax.sql.DataSource;
import org.jboss.logging.Logger;

/** The tickets of one listed page that wait to be read, and the checkpoint that goes on when the last one is done. */
@ApplicationScoped
class WorkScanBatch {
    private static final Logger LOG = Logger.getLogger(WorkScanBatch.class);
    /** Reads of one ticket that may fail before the pass goes on without it. */
    private static final int MAX_CANDIDATE_FAILURES = 3;

    @Inject DataSource dataSource;
    @Inject WorkSourceRegistry sources;
    @Inject WorkPolicyRegistry policies;

    /** A ticket to read, and whether it is here only for its stopped item. */
    record Staged(WorkIssueLocation issue, boolean stopped) {}

    /** A staged ticket. {@code stopped}: no list named it; it is here because a failed read stopped its item. */
    record Candidate(UUID batch, int position, WorkIssueLocation issue, boolean stopped) {
        String deliveryId() { return "scan-" + batch + "-" + position; }
    }

    Candidate next(WorkSourceRegistry.Source source) {
        try (Connection c = dataSource.getConnection()) { return next(c, source); }
        catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    Candidate next(Connection c, WorkSourceRegistry.Source source) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT batch_id,position,issue_id,issue_key,tracker_url,stopped"
                + " FROM work_scan_candidate WHERE source_id=? ORDER BY position LIMIT 1")) {
            ps.setObject(1, source.id());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Candidate(rs.getObject(1, UUID.class), rs.getInt(2),
                        location(source, rs.getString(3), rs.getString(4), rs.getString(5)), rs.getBoolean(6)) : null;
            }
        }
    }

    private static WorkIssueLocation location(WorkSourceRegistry.Source source, String... row) {
        return new WorkIssueLocation(new WorkIssueRef(source.type(), source.origin(), source.projectId(), row[0]), row[1], URI.create(row[2]));
    }

    /**
     * Adds every item that a failed tracker read stopped. Their tickets did not change, so a list of changes does not
     * name them, and the next good read is what moves such an item on; a full list leaves out a ticket that is closed.
     * They come back on each pass until a read recovers them, whatever their reads answer, so they need not hold the
     * pass's time; the request budget paces them.
     */
    static void addStopped(Connection c, WorkSourceRegistry.Source source, List<Staged> pending) throws SQLException {
        Set<String> listed = new HashSet<>();
        pending.forEach(staged -> listed.add(staged.issue().ref().issueId()));
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT issue_id,issue_key,tracker_url FROM work_item
                 WHERE source_id=? AND workflow_status='awaiting_input' AND reason=ANY(?) ORDER BY updated_at,id
                """)) {
            ps.setObject(1, source.id());
            ps.setArray(2, c.createArrayOf("text", WorkEvidence.TRANSIENT.toArray(String[]::new)));
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) if (listed.add(rs.getString(1)))
                    pending.add(new Staged(location(source, rs.getString(1), rs.getString(2), rs.getString(3)), true));
            }
        }
    }

    /** One page's tickets, and the cursor of the page after it. */
    record Page(UUID sourceId, String nextCursor, List<Staged> tickets) {}

    void write(Connection c, Page page) throws SQLException {
        UUID batch = UUID.randomUUID();
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_source SET scan_batch=?,scan_next_cursor=?,scan_requested=true WHERE id=?")) {
            ps.setObject(1, batch); ps.setString(2, page.nextCursor()); ps.setObject(3, page.sourceId()); ps.executeUpdate();
        }
        int position = 0;
        for (Staged staged : page.tickets()) {
            WorkIssueLocation issue = staged.issue();
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO work_scan_candidate(source_id,batch_id,position,issue_id,issue_key,tracker_url,stopped)"
                    + " VALUES (?,?,?,?,?,?,?)")) {
                ps.setObject(1, page.sourceId()); ps.setObject(2, batch); ps.setInt(3, position++); ps.setString(4, issue.ref().issueId());
                ps.setString(5, issue.issueKey()); ps.setString(6, issue.link().toString()); ps.setBoolean(7, staged.stopped()); ps.executeUpdate();
            }
        }
    }

    /**
     * A ticket that could not be read goes behind the others of its page, so it cannot hold them. After
     * {@value #MAX_CANDIDATE_FAILURES} failures the pass goes on without it and is not complete, so the next pass starts
     * from the same time and lists it again. A stopped item's ticket leaves after one failure and holds nothing: the next
     * pass adds it by itself, and a ticket that is gone would hold the time for good.
     */
    void setAside(WorkSourceRegistry.Source source, Candidate candidate) {
        QuarkusTransaction.requiringNew().run(() -> {
            try (Connection c = dataSource.getConnection()) {
                WorkSourceRegistry.Source current = sources.get(c, source.id(), true).orElseThrow();
                Integer failures = countFailure(c, source.id(), candidate);
                if (failures == null) return;
                if (!candidate.stopped() && failures < MAX_CANDIDATE_FAILURES) { moveBehind(c, source.id(), candidate); return; }
                if (!candidate.stopped()) WorkScanPass.incomplete(c, source.id());
                LOG.warnf("Work source %s goes on without one ticket that could not be read (%d); the next pass asks for it again",
                        source.id(), failures);
                done(c, current, candidate);
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        });
    }

    /** The failures of this candidate so far, or null when it is no longer staged. */
    private static Integer countFailure(Connection c, UUID source, Candidate candidate) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_scan_candidate SET failures=failures+1"
                + " WHERE source_id=? AND batch_id=? AND position=? RETURNING failures")) {
            ps.setObject(1, source); ps.setObject(2, candidate.batch()); ps.setInt(3, candidate.position());
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getInt(1) : null; }
        }
    }

    /** A position is never used twice in a batch, because a receipt names it. A candidate that is alone keeps its own. */
    private static void moveBehind(Connection c, UUID source, Candidate candidate) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_scan_candidate SET position=last.position+1
                  FROM (SELECT max(position) AS position FROM work_scan_candidate WHERE source_id=? AND batch_id=?) last
                 WHERE source_id=? AND batch_id=? AND work_scan_candidate.position=? AND last.position>?
                """)) {
            ps.setObject(1, source); ps.setObject(2, candidate.batch());
            ps.setObject(3, source); ps.setObject(4, candidate.batch());
            ps.setInt(5, candidate.position()); ps.setInt(6, candidate.position());
            ps.executeUpdate();
        }
    }

    /** Takes one ticket off the page. After the last one the pass goes to the next page, or it ends. */
    void done(Connection c, WorkSourceRegistry.Source source, Candidate candidate) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("DELETE FROM work_scan_candidate WHERE source_id=? AND batch_id=? AND position=?")) {
            ps.setObject(1, source.id()); ps.setObject(2, candidate.batch()); ps.setInt(3, candidate.position());
            if (ps.executeUpdate() != 1) throw new IllegalStateException("Scan checkpoint changed");
        }
        if (next(c, source) != null) return;
        try (PreparedStatement ps = c.prepareStatement("SELECT scan_next_cursor FROM work_source WHERE id=?")) {
            ps.setObject(1, source.id());
            try (ResultSet rs = ps.executeQuery()) { rs.next(); advance(c, source.id(), rs.getString(1)); }
        }
    }

    /** The page is done: the cursor moves to the next one, and after the last page the pass ends. */
    void advance(Connection c, UUID source, String next) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_source SET scan_cursor=?,scan_requested=?,scan_batch=NULL,scan_next_cursor=NULL,"
                + "health='healthy',checked_at=now() WHERE id=?")) {
            ps.setString(1, next); ps.setBoolean(2, next != null); ps.setObject(3, source); ps.executeUpdate();
        }
        if (next != null) return;
        WorkSourceRegistry.Source current = sources.get(c, source, true).orElseThrow();
        WorkScanPass.finish(c, source, WorkScanPass.basisOf(current, policies.get(c, current.repositoryId(), true).revision()));
    }
}
