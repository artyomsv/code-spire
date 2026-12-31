package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkLimitStop;
import java.sql.Array;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;

/**
 * Whether a reviewed head already had its one batch. A head is fixed at most once per generation, except where a person's
 * Recheck may ask again, and except for a base commit that no round merged into it (artyomsv/code-spire#754). Caller holds
 * the item lock, and the item's limits still count every run, so nothing repeats by itself.
 */
final class WorkReviewFixHeads {
    /** The rounds of one head. {@link #bind} binds its first three parameters, and the round is {@code f}. */
    private static final String OF_HEAD = " FROM work_review_fix f WHERE f.work_item_id=? AND f.generation=? AND f.reviewed_head=?";
    /** A fix that stopped at a limit: it merged and repaired nothing. Takes the {@link WorkLimitStop#FIX_STOPS} as an array. */
    private static final String STOPPED_AT_LIMIT = "(COALESCE(f.reason,'')='review_fix_stopped' AND COALESCE(f.note,'') = ANY(?))";
    /** A round of a conflict that {@link #release} frees: its base may be merged again. Takes the same array. */
    private static final String REPEATABLE = "(COALESCE(f.reason,'') IN ('review_fix_conflict_run_failed','review_fix_merge_missing',"
            + "'review_fix_protected_paths','review_fix_publication_failed','review_fix_forge_refused') OR " + STOPPED_AT_LIMIT + ")";
    /**
     * Nothing of the item can still push: no run is at work, no run since {@code f} began waits for its delivery without a
     * hold or has pushed, and every delivery has ended. {@code f} is a row with {@code work_item_id} and {@code created_at}.
     * A plan's earlier steps wait for a delivery for ever, so only the runs since {@code f} are asked about theirs.
     */
    static final String ITEM_SETTLED = """
            NOT EXISTS (SELECT 1 FROM factory_run r WHERE r.work_item_id=f.work_item_id AND r.kind<>'FIX'
                AND (r.status IN ('queued','running','dispatch_uncertain')
                     OR r.started_at>=f.created_at
                        AND (r.pushed_ref IS NOT NULL OR r.failure_facts::jsonb->>'pushed'='true'
                             OR r.status='awaiting_delivery'
                                AND NOT EXISTS (SELECT 1 FROM work_run_hold_outbox h WHERE h.run_id=r.run_id))))
            AND NOT EXISTS (SELECT 1 FROM work_delivery_effect d
                WHERE d.work_item_id=f.work_item_id AND d.state NOT IN ('delivered','refused'))""";
    /**
     * The round {@code f} pushed nothing and can push nothing any more. A person's {@code /fix} is not part of it: callers
     * ask {@link WorkReviewFixRows#manualFixHolds} first.
     */
    static final String SETTLED = "(f.fixed_head IS NULL AND f.state<>'fixing' AND " + ITEM_SETTLED + ")";

    private WorkReviewFixHeads() {}

    /**
     * Whether the head had its batch for findings or checks. A round counts until it is superseded, and one that a conflict's
     * repair replaced still counts: the conflict can go away again, and the checks already had their repair.
     */
    static boolean made(Connection c, WorkItemEvent item, String head) throws SQLException {
        return occupied(c, item, head) || replacedByConflict(c, item, head);
    }

    static boolean replacedByConflict(Connection c, WorkItemEvent item, String head) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1" + OF_HEAD
                + " AND f.superseded AND NOT f.repairs_conflict AND NOT " + STOPPED_AT_LIMIT + " " + """
                AND EXISTS (SELECT 1 FROM work_review_fix n WHERE n.work_item_id=f.work_item_id AND n.generation=f.generation
                      AND n.reviewed_head=f.reviewed_head AND n.repairs_conflict AND n.created_at>f.created_at)""")) {
            bind(ps, item, head);
            ps.setArray(4, fixStops(c));
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    /** Whether a round that is not superseded has the head. Only one can: the unique index of V162. */
    static boolean occupied(Connection c, WorkItemEvent item, String head) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT 1" + OF_HEAD + " AND NOT f.superseded")) {
            bind(ps, item, head);
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    /**
     * Whether the head may get no batch. A conflict is answered only by a round that merged this base commit, so an earlier
     * round for something else keeps it from its repair only while that round may still push. One that a round for another
     * base replaced still answers for its own: the base can come back.
     *
     * @param base the requested pin, or null for an unpinned repair
     */
    static boolean usedFor(Connection c, WorkItemEvent item, String head, WorkReviewFixRows.Base base) throws SQLException {
        if (base == null || !base.conflict()) return made(c, item, head);
        try (PreparedStatement ps = c.prepareStatement("SELECT 1" + OF_HEAD
                + " AND (f.repairs_conflict AND f.base_tip=? AND (NOT f.superseded OR NOT " + REPEATABLE + ") OR NOT " + SETTLED + ")")) {
            bind(ps, item, head);
            ps.setString(4, base.tip());
            ps.setArray(5, fixStops(c));
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    /** Whether a conflict round that ran merged this base commit into the head, superseded or not. */
    static boolean merged(Connection c, WorkItemEvent item, String head, String tip) throws SQLException {
        return mergedBases(c, item, head).contains(tip);
    }

    /** The base commits that the head's conflict rounds merged. A round that a limit stopped never ran, so it merged none. */
    static Set<String> mergedBases(Connection c, WorkItemEvent item, String head) throws SQLException {
        Set<String> bases = new HashSet<>();
        try (PreparedStatement ps = c.prepareStatement("SELECT f.base_tip" + OF_HEAD + " AND f.repairs_conflict AND NOT " + STOPPED_AT_LIMIT
                + " AND COALESCE(f.reason,'') NOT IN ('review_fix_item_limit_reached','review_fix_conflict_limit_reached')")) {
            bind(ps, item, head);
            ps.setArray(4, fixStops(c));
            try (ResultSet rs = ps.executeQuery()) { while (rs.next()) bases.add(rs.getString(1)); }
        }
        return bases;
    }

    /** The head's round makes room for a conflict's repair, in the transaction that inserts it. The item keeps showing it. */
    static void supersede(Connection c, WorkItemEvent item, String head) throws SQLException {
        update(c, """
                UPDATE work_review_fix SET superseded=true,updated_at=now()
                 WHERE work_item_id=? AND generation=? AND reviewed_head=? AND NOT superseded""", item, head);
    }

    /**
     * Frees this head after a hand-off that must not use it up. One for a limit, which the operator may have raised, made
     * no run and is removed. One of a base merge whose run failed or was refused (artyomsv/code-spire#694) pushed nothing,
     * but it has a run and a reason: it is superseded (V162), and the item keeps showing it beside the new round. So is
     * one whose fix stopped at a limit (artyomsv/code-spire#755); a fix that a person cancelled has no such note and stays.
     */
    static void release(Connection c, WorkItemEvent item, String head) throws SQLException {
        update(c, """
                DELETE FROM work_review_fix WHERE work_item_id=? AND generation=? AND reviewed_head=? AND state='handed' AND NOT superseded
                   AND reason IN ('review_fix_item_limit_reached','review_fix_conflict_limit_reached')""", item, head);
        update(c, """
                UPDATE work_review_fix f SET superseded=true,updated_at=now()
                 WHERE work_item_id=? AND generation=? AND reviewed_head=? AND state='handed' AND NOT superseded AND repairs_conflict
                   AND reason IN ('review_fix_conflict_run_failed','review_fix_merge_missing','review_fix_protected_paths')
                """ + " AND " + ITEM_SETTLED, item, head);
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_review_fix SET superseded=true,updated_at=now()
                 WHERE work_item_id=? AND generation=? AND reviewed_head=? AND state='handed' AND NOT superseded
                   AND reason='review_fix_stopped' AND note = ANY(?)""")) {
            bind(ps, item, head);
            ps.setArray(4, fixStops(c));
            ps.executeUpdate();
        }
    }

    private static Array fixStops(Connection c) throws SQLException {
        return c.createArrayOf("text", WorkLimitStop.FIX_STOPS.toArray());
    }

    private static void update(Connection c, String sql, WorkItemEvent item, String head) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(sql)) {
            bind(ps, item, head);
            ps.executeUpdate();
        }
    }

    /** Binds the head to the first three parameters. */
    static void bind(PreparedStatement ps, WorkItemEvent item, String head) throws SQLException {
        ps.setString(1, item.workItemId());
        ps.setLong(2, item.generation());
        ps.setString(3, head);
    }
}
