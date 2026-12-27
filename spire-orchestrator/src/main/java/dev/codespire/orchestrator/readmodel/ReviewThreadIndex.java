package dev.codespire.orchestrator.readmodel;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * A review's stored threads, as its findings are joined to them.
 *
 * @param threadByLoc  {@code path:line} to the thread of the newest finding posted there
 * @param summaryRefs  the threads of its summary comments
 * @param resolvedRefs the threads resolved on the forge
 * @param locByThread  every located thread, findings included: "where is THIS thread" has one answer per thread, so
 *                     unlike {@code threadByLoc} there is no contest to resolve
 */
record ReviewThreadIndex(Map<String, String> threadByLoc, Set<String> summaryRefs, Set<String> resolvedRefs,
                         Map<String, String> locByThread) {

    private record ThreadRow(String threadRef, String path, Integer line, boolean isSummary, boolean resolved,
                             boolean isFinding) {

        static ThreadRow of(ResultSet rs) throws SQLException {
            return new ThreadRow(rs.getString("thread_ref"), rs.getString("path"), (Integer) rs.getObject("line"),
                    rs.getBoolean("is_summary"), rs.getBoolean("resolved"), rs.getBoolean("is_finding"));
        }
    }

    /** The threads of {@code reviewId}, on the caller's connection. */
    static ReviewThreadIndex of(Connection c, String reviewId) throws SQLException {
        ReviewThreadIndex index = new ReviewThreadIndex(new HashMap<>(), new HashSet<>(), new HashSet<>(), new HashMap<>());
        try (PreparedStatement ps = c.prepareStatement(
                // Insertion order, so "last row per loc wins" means newest. Ordering by thread_ref
                // instead would sort by a provider-shaped string.
                "SELECT thread_ref, path, line, is_summary, resolved, is_finding FROM review_thread "
                        + "WHERE review_id = ? ORDER BY seq")) {
            ps.setString(1, reviewId);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    index.add(ThreadRow.of(rs));
                }
            }
        }
        return index;
    }

    private void add(ThreadRow t) {
        if (t.isSummary()) {
            summaryRefs.add(t.threadRef());
        }
        if (t.resolved()) {
            resolvedRefs.add(t.threadRef());
        }
        if (t.path() == null || t.line() == null) {
            return;
        }
        String loc = t.path() + ":" + t.line();
        locByThread.put(t.threadRef(), loc);
        // is_finding, not merely "has a location" (V27): a human can start a thread ON a flagged
        // line, and since this index is last-wins by seq that newer thread would win -- then
        // a verdict would get the HUMAN's thread to reply into and resolve.
        if (t.isFinding()) {
            // A finding re-posted at the same loc across re-review rounds (e.g. a rename made the
            // exclusion miss it) leaves several review_thread rows for one anchor. The LAST row
            // wins, and rows arrive in insertion order (seq), so a verdict targets the CURRENT
            // finding's thread rather than a stale, already-resolved older one (the "outdated
            // instead of resolved" bug). Recency comes from our own write order -- never from
            // comparing thread refs, whose form is the provider's business.
            threadByLoc.put(loc, t.threadRef());
        }
    }
}
