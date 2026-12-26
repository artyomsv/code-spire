package dev.codespire.orchestrator.work;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.orchestrator.attention.StoredTime;
import dev.codespire.worksource.WorkSourceType;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;

/** Current workflow conditions; a superseded policy observation cannot keep an attention row alive. */
public final class WorkAttentionRows {
    static final String PUBLISHER_NOT_READY = "WORK_PUBLISHER_NOT_READY";
    static final String DELIVERY_HOST_AWAY = "WORK_DELIVERY_HOST_AWAY";

    private WorkAttentionRows() {}

    /** What the bell says of each item whose delivery waits for this reason. */
    private record DeliveryWait(String reason, String code, String message) {
        AttentionView of(String itemId, String ticket) {
            return new AttentionView(code, AttentionView.Severity.WARNING, ticket, message, "/work-items/" + itemId);
        }
    }

    private static final List<DeliveryWait> DELIVERY_WAITS = List.of(
            // Only a reason that is no fault of a build store: BuildStoreAttentionRows has one row for a silent store.
            new DeliveryWait(WorkDeliveryStores.NOT_READY, PUBLISHER_NOT_READY,
                    "A finished build is not delivered, because the run worker could not make its publisher ready. It is tried again each minute."
                            + " The log of the run worker names the cause."),
            // One for each item: this wait has no end of its own.
            new DeliveryWait(WorkDeliveryHosts.REASON, DELIVERY_HOST_AWAY,
                    "A finished build is not delivered, because no run worker that can read it is at work. It waits until the run worker of the host"
                            + " that made it is back. If that host is gone for good, stop the item."));

    private static void deliveriesThatWait(Connection c, List<AttentionView> rows, DeliveryWait wait) throws SQLException {
        try (var ps = c.prepareStatement("""
                SELECT w.id,w.issue_key FROM work_item w WHERE EXISTS (SELECT 1 FROM work_delivery_effect d
                WHERE d.work_item_id=w.id AND d.state IN ('pending','publishing') AND d.reason=?) ORDER BY w.id
                """)) {
            ps.setString(1, wait.reason());
            try (var rs = ps.executeQuery()) {
                while (rs.next()) rows.add(wait.of(rs.getString(1), rs.getString(2)));
            }
        }
    }

    public static void collect(Connection c, List<AttentionView> rows) throws SQLException {
        try (var ps = c.prepareStatement("""
                SELECT w.id,w.issue_key,w.updated_at FROM work_item w
                JOIN work_repository_policy p ON p.repository_id=w.repository_id AND p.revision=w.policy_revision
                JOIN work_source s ON s.id=w.source_id
                JOIN scm_provider a ON a.id=s.account_id
                JOIN repository r ON r.id=w.repository_id
                WHERE w.policy_clamped AND s.enabled AND a.enabled AND r.enabled
                ORDER BY w.id
                """); var rs = ps.executeQuery()) {
            while (rs.next()) rows.add(new AttentionView("WORK_POLICY_CLAMPED", AttentionView.Severity.WARNING,
                    rs.getString(2), "The requested profile is restricted by the current ceiling, applied labels or admission policy.",
                    "/work-items/" + rs.getString(1)).withSince(StoredTime.of(rs, "updated_at")));
        }
        try(var ps=c.prepareStatement("""
                SELECT w.id,w.issue_key,g.state,CASE WHEN g.state='OPEN' THEN g.opened_at ELSE g.expires_at END AS since FROM work_item_gate g JOIN work_item w ON w.id=g.work_item_id
                AND w.generation=g.generation AND w.phase=g.phase
                WHERE g.state='OPEN' OR (g.state='EXPIRED' AND w.reason='gate_expired') ORDER BY g.expires_at,g.id
                """);var rs=ps.executeQuery()) {
            while(rs.next()) {
                boolean open="OPEN".equals(rs.getString(3));
                rows.add(new AttentionView(open?"WORK_APPROVAL_OPEN":"WORK_APPROVAL_EXPIRED",AttentionView.Severity.WARNING,
                        rs.getString(2),open?"A workflow phase is waiting for an operator decision.":"An approval expired; explicit re-admission is required.",
                        open?"/approvals":"/work-items/"+rs.getString(1)).withSince(StoredTime.of(rs,"since")));
            }
        }
        for(DeliveryWait wait:DELIVERY_WAITS)deliveriesThatWait(c,rows,wait);
        // Land handed these to the operator (spec §7.6): no gate is open, so the approval rows above do not list them.
        try(var ps=c.prepareStatement("""
                SELECT w.id,w.issue_key,w.updated_at FROM work_item w WHERE w.phase='land' AND w.workflow_status='awaiting_input' AND w.reason=ANY(?)
                ORDER BY w.updated_at,w.id
                """)) {
            ps.setArray(1,c.createArrayOf("text",WorkItemLifecycle.LAND_HANDOFF_REASONS.toArray(String[]::new)));
            try(var rs=ps.executeQuery()) {
                while(rs.next())rows.add(new AttentionView("WORK_LAND_HANDED",AttentionView.Severity.WARNING,rs.getString(2),
                        "Land was handed to an operator: retry land or stop the item.","/work-items/"+rs.getString(1)).withSince(StoredTime.of(rs,"updated_at")));
            }
        }
        try(var ps=c.prepareStatement("""
                SELECT s.name,a.enabled AND r.enabled AND s.health=? AS limited
                  FROM work_source s JOIN scm_provider a ON a.id=s.account_id JOIN repository r ON r.id=s.repository_id
                 WHERE s.enabled AND (NOT a.enabled OR NOT r.enabled OR s.health NOT IN ('healthy','not_checked') AND NOT (s.health=? AND s.type=ANY(?)))
                 ORDER BY s.id
                """)) {
            // Where requests are counted, the bell already names the account that is limited (ForgeApiLimitAttentionRows).
            ps.setString(1,WorkRateWait.REASON);ps.setString(2,WorkRateWait.REASON);
            ps.setArray(3,c.createArrayOf("text",Arrays.stream(WorkSourceType.values()).filter(WorkSourceType::countsRequests).map(Enum::name).toArray(String[]::new)));
            try(var rs=ps.executeQuery()) {
                while(rs.next())rows.add(new AttentionView("WORK_SOURCE_UNAVAILABLE",AttentionView.Severity.WARNING,rs.getString(1),
                        rs.getBoolean(2)?"The tracker limits the requests of this account. The scan goes on by itself when the limit ends."
                                :"The tracker or its serving account needs attention before work can continue.","/settings/work-sources"));
            }
        }
    }
}
