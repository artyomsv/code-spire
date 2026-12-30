package dev.codespire.orchestrator.work;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

/** Check the sorted proposal history in bounded rounds. A change to the history or authority starts over. */
record WorkProposalBatch(Map<Long, String> pulls, String basis, int checked, boolean last) {
    static int limit(WorkSourceRegistry.Source source) {
        // Leave room for the page, client, title round and fresh ticket read even after a cold restart.
        return WorkScanWaits.scanShare(source.type()) / 2;
    }

    static WorkProposalBatch next(Connection c, WorkTicketClosure.Binding seen, Map<Long, String> pulls)
            throws SQLException {
        var source = seen.source();
        String basis = seen.revision() + ":" + source.version() + ":" + seen.policyRevision() + ":" + seen.lastOpen();
        int checked = 0;
        try (var ps = c.prepareStatement("""
                SELECT proposals_checked FROM work_closure_recheck
                 WHERE work_item_id=? AND token=? AND proposal_basis=?
                """)) {
            ps.setString(1, seen.id());
            ps.setObject(2, seen.recheck());
            ps.setString(3, basis);
            try (var rows = ps.executeQuery()) {
                if (rows.next()) checked = rows.getInt(1);
            }
        }
        if (checked < 0 || checked >= pulls.size()) checked = 0;
        Map<Long, String> batch = new LinkedHashMap<>();
        pulls.entrySet().stream().skip(checked).limit(limit(source))
                .forEachOrdered(entry -> batch.put(entry.getKey(), entry.getValue()));
        int end = checked + batch.size();
        return new WorkProposalBatch(batch, basis, end, end == pulls.size());
    }
}
