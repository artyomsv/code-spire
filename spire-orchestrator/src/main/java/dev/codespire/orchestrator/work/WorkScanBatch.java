package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.WorkItemIds;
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
import java.util.List;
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
    @Inject WorkItemTitles titles;

    enum Purpose { LISTED, RECOVERY, CLOSURE }

    /** Only unlisted tickets outside recovery can skip the label audit. */
    record Candidate(UUID batch, int position, WorkIssueLocation issue, Purpose purpose, UUID recheck) {
        boolean stopped() { return purpose == Purpose.RECOVERY; }
        boolean closureOnly() { return purpose == Purpose.CLOSURE; }
        String deliveryId() { return "scan-" + batch + "-" + position; }
    }

    Candidate next(WorkSourceRegistry.Source source) {
        try (Connection c = dataSource.getConnection()) { return next(c, source); }
        catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    Candidate next(Connection c, WorkSourceRegistry.Source source) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT batch_id,position,issue_id,issue_key,tracker_url,stopped,closure_only,recheck_token"
                + " FROM work_scan_candidate WHERE source_id=? ORDER BY title_due DESC,position LIMIT 1")) {
            ps.setObject(1, source.id());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? new Candidate(rs.getObject(1, UUID.class), rs.getInt(2),
                        location(source, rs.getString(3), rs.getString(4), rs.getString(5)),
                        rs.getBoolean(6) ? Purpose.RECOVERY : rs.getBoolean(7) ? Purpose.CLOSURE : Purpose.LISTED,
                        rs.getObject(8, UUID.class)) : null;
            }
        }
    }

    private static WorkIssueLocation location(WorkSourceRegistry.Source source, String... row) {
        return new WorkIssueLocation(new WorkIssueRef(source.type(), source.origin(), source.projectId(), row[0]), row[1], URI.create(row[2]));
    }

    record Page(UUID source, String nextCursor, List<WorkIssueLocation> listed, WorkScanPass pass) {}

    /** Listed tickets take precedence on every page, including over recovery for the same identity. */
    boolean write(Connection c, Page page) throws SQLException {
        UUID source = page.source();
        UUID batch = UUID.randomUUID();
        int position = 0;
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO work_scan_candidate(source_id,batch_id,position,issue_id,issue_key,tracker_url)
                SELECT ?,?,?,?,?,? WHERE NOT EXISTS (SELECT 1 FROM work_scan_seen WHERE source_id=? AND issue_id=?)
                """)) {
            for (WorkIssueLocation issue : page.listed()) {
                ps.setObject(1, source);
                ps.setObject(2, batch);
                ps.setInt(3, position);
                ps.setString(4, issue.ref().issueId());
                ps.setString(5, issue.issueKey());
                ps.setString(6, issue.link().toString());
                ps.setObject(7, source);
                ps.setString(8, issue.ref().issueId());
                position += ps.executeUpdate();
            }
        }
        if (page.nextCursor() == null) position += remaining(c, new Batch(page, batch), position);
        if (position == 0) return false;
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_source SET scan_batch=?,scan_next_cursor=?,scan_requested=true WHERE id=?")) {
            ps.setObject(1, batch);
            ps.setString(2, page.nextCursor());
            ps.setObject(3, source);
            ps.executeUpdate();
        }
        return true;
    }

    private record Batch(Page page, UUID id) {}

    private static final String BACKLOG = """
                WITH candidates AS (
                    SELECT id,source_id,issue_id,issue_key,tracker_url,updated_at,NULL::uuid AS token,
                           (workflow_status='awaiting_input' AND coalesce(reason=ANY(?),false)) AS recovery
                      FROM work_item
                     WHERE source_id=? AND NOT left_out
                       AND workflow_status NOT IN ('completed','retired','not_eligible')
                       AND (? OR (workflow_status='awaiting_input' AND reason=ANY(?)))
                    UNION ALL
                    SELECT w.id,w.source_id,w.issue_id,w.issue_key,w.tracker_url,w.updated_at,r.token,false
                      FROM work_closure_recheck r JOIN work_item w
                        ON w.id=r.work_item_id AND w.source_id=r.source_id AND w.generation=r.generation
                     WHERE r.source_id=? AND ? AND NOT w.left_out
                       AND w.workflow_status NOT IN ('completed','retired','not_eligible','ignored')
                ), items AS (
                    SELECT DISTINCT ON (w.issue_id) w.* FROM candidates w
                     WHERE NOT EXISTS (SELECT 1 FROM work_scan_seen s WHERE s.source_id=w.source_id AND s.issue_id=w.issue_id)
                       AND NOT EXISTS (SELECT 1 FROM work_scan_candidate p WHERE p.source_id=w.source_id AND p.issue_id=w.issue_id)
                     ORDER BY w.issue_id,recovery DESC,w.id
                )
                INSERT INTO work_scan_candidate(source_id,batch_id,position,issue_id,issue_key,tracker_url,stopped,closure_only,recheck_token)
                SELECT source_id,?,? + row_number() OVER (ORDER BY recovery DESC,updated_at,id) - 1,
                       issue_id,issue_key,tracker_url,recovery,NOT recovery,token FROM items
                """;

    /** Stage the backlog in one statement after the last list, even when every page was empty. */
    private static int remaining(Connection c, Batch batch, int start) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(BACKLOG)) {
            java.sql.Array reasons = c.createArrayOf("text", WorkEvidence.TRANSIENT.toArray(String[]::new));
            ps.setArray(1, reasons);
            ps.setObject(2, batch.page().source());
            ps.setBoolean(3, batch.page().pass().since() == null);
            ps.setArray(4, reasons);
            ps.setObject(5, batch.page().source());
            ps.setBoolean(6, batch.page().pass().since() != null);
            ps.setObject(7, batch.id());
            ps.setInt(8, start);
            return ps.executeUpdate();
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
                if (!current.enabled() || !source.version().equals(current.version())
                        || !source.accountId().equals(current.accountId())) return;
                Integer failures = countFailure(c, source.id(), candidate);
                if (failures == null) return;
                if (!candidate.stopped() && failures < MAX_CANDIDATE_FAILURES) { moveBehind(c, source.id(), candidate); return; }
                if (!candidate.stopped()) WorkScanPass.incomplete(c, source.id());
                LOG.warnf("Work source %s goes on without one ticket that could not be read (%d); the next pass asks for it again",
                        source.id(), failures);
                // A timeout is a try too. Do not immediately repeat it in the title round.
                if (candidate.stopped() || candidate.closureOnly()) {
                    titles.checked(c, List.of(WorkItemIds.of(source.scm(), source.forgeOrigin(),
                            source.repository(), candidate.issue().ref())));
                }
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
                UPDATE work_scan_candidate SET title_due=false,position=last.position+1
                  FROM (SELECT max(position) AS position FROM work_scan_candidate WHERE source_id=? AND batch_id=?) last
                 WHERE source_id=? AND batch_id=? AND work_scan_candidate.position=? AND (last.position>? OR title_due)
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
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO work_scan_seen(source_id,issue_id) VALUES (?,?) ON CONFLICT DO NOTHING")) {
            ps.setObject(1, source.id());
            ps.setString(2, candidate.issue().ref().issueId());
            ps.executeUpdate();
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
