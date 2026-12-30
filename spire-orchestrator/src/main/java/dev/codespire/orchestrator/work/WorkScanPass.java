package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkPreparation;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import javax.sql.DataSource;

/**
 * One pass over a source's list, from its first page to its last, across sweeps and restarts.
 *
 * <p>A pass asks only for the tickets that changed since the last complete pass began, less an overlap for clocks and for
 * a forge that shows a change late. The time moves on only when a pass ends with every ticket read, so a crash, a failed
 * read or a pass that stopped part way loses nothing: the next pass asks from the same time again. A full pass runs when
 * there is no such time, when the policy, the account or the allowlist changed, when a person asked for one, and every
 * {@value #FULL_PASS_HOURS} hours for what a list of changes cannot show.
 *
 * @param first the pass begins with the page about to be read
 * @param startedAt when it began, by the database clock; null for one that an older version began
 * @param since the time its list starts from; null for a full pass
 * @param basis what it is read under
 */
record WorkScanPass(boolean first, Instant startedAt, Instant since, String basis) {
    static final int FULL_PASS_HOURS = 6;
    static final int OVERLAP_MINUTES = 10;

    /** The policy, the versions of the source, its repository and its account, and the allowlist, as one word. */
    static String basisOf(WorkSourceRegistry.Source source, long policyRevision) {
        // Older passes cannot certify full coverage.
        return WorkPreparation.digest("coverage-v1\n" + policyRevision + "\n" + WorkItemTransitions.authority(source));
    }

    /** The pass that the source's cursor is in, or the one that begins now. */
    static WorkScanPass open(DataSource dataSource, WorkSourceRegistry.Source source, long policyRevision) {
        String basis = basisOf(source, policyRevision);
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement("""
                SELECT now(),CASE WHEN scan_full_requested_at IS NULL AND scan_watermark_basis=?
                                   AND scan_full_at > now()-make_interval(hours => ?)
                           THEN scan_watermark-make_interval(mins => ?) END,
                       scan_pass_started_at,scan_pass_since,scan_pass_basis
                  FROM work_source WHERE id=?
                """)) {
            ps.setString(1, basis);
            ps.setInt(2, FULL_PASS_HOURS);
            ps.setInt(3, OVERLAP_MINUTES);
            ps.setObject(4, source.id());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new IllegalStateException("Work source " + source.id() + " is not registered");
                if (source.cursor() == null) return new WorkScanPass(true, instant(rs, 1), instant(rs, 2), basis);
                return new WorkScanPass(false, instant(rs, 3), instant(rs, 4), rs.getString(5));
            }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** Records the pass with its first page, in the same transaction, so the two cannot disagree after a crash. */
    void begin(Connection c, UUID source) throws SQLException {
        clearSeen(c, source);
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_source SET scan_pass_started_at=?,scan_pass_since=?,"
                + "scan_pass_basis=?,scan_incomplete=false WHERE id=?")) {
            ps.setTimestamp(1, Timestamp.from(startedAt));
            ps.setTimestamp(2, since == null ? null : Timestamp.from(since));
            ps.setString(3, basis);
            ps.setObject(4, source);
            ps.executeUpdate();
        }
    }

    /** A ticket of this pass could not be read as far as it should be, so the next pass starts from the same time. */
    static void incomplete(Connection c, UUID source) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_source SET scan_incomplete=true WHERE id=?")) {
            ps.setObject(1, source);
            ps.executeUpdate();
        }
    }

    /**
     * The last page is done. The time moves on only for a complete pass read under the authority that still holds;
     * after a change of it the next pass, a full one, starts at once.
     *
     * <p>A person's request ends with the complete full pass that began after it. One that arrived while a pass ran gets
     * its own pass at once, because that pass may have read its first pages already. A full pass that is not complete
     * keeps the request for the usual next pass, and does not start again at once.
     */
    static void finish(Connection c, UUID source, String basisNow) throws SQLException {
        clearSeen(c, source);
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_source s SET
                    scan_last_pass_started_at=s.scan_pass_started_at,
                    scan_watermark=CASE WHEN p.complete THEN s.scan_pass_started_at ELSE s.scan_watermark END,
                    scan_watermark_basis=CASE WHEN p.complete THEN s.scan_pass_basis ELSE s.scan_watermark_basis END,
                    scan_full_at=CASE WHEN p.complete AND s.scan_pass_since IS NULL THEN s.scan_pass_started_at ELSE s.scan_full_at END,
                    scan_full_requested_at=CASE WHEN p.complete AND NOT p.unserved THEN NULL ELSE s.scan_full_requested_at END,
                    scan_requested=p.changed OR p.unserved,
                    scan_pass_started_at=NULL,scan_pass_since=NULL,scan_pass_basis=NULL,scan_incomplete=false
                  FROM (SELECT id,scan_pass_started_at IS NOT NULL AND NOT scan_incomplete AND scan_pass_basis=? AS complete,
                               scan_pass_started_at IS NOT NULL AND scan_pass_basis<>? AS changed,
                               scan_full_requested_at IS NOT NULL AND (scan_pass_started_at IS NULL OR scan_pass_since IS NOT NULL
                                   OR scan_full_requested_at>scan_pass_started_at) AS unserved
                          FROM work_source WHERE id=?) p
                 WHERE s.id=p.id
                """)) {
            ps.setString(1, basisNow);
            ps.setString(2, basisNow);
            ps.setObject(3, source);
            ps.executeUpdate();
        }
    }

    private static void clearSeen(Connection c, UUID source) throws SQLException {
        try (var ps = c.prepareStatement("DELETE FROM work_scan_seen WHERE source_id=?")) {
            ps.setObject(1, source);
            ps.executeUpdate();
        }
    }

    private static Instant instant(ResultSet rs, int column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toInstant();
    }
}
