package dev.codespire.orchestrator.work;

import dev.codespire.contract.attention.AttentionView;
import dev.codespire.contract.attention.AttentionView.Severity;
import jakarta.enterprise.context.ApplicationScoped;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;

/**
 * One bell row for each build store that holds up a delivery. The row says no count and no time, because the bell pushes
 * the whole list on every change of a row, and no address, because the settings show that to an admin only.
 */
@ApplicationScoped
public class BuildStoreAttentionRows {

    static final String CODE = "BUILD_STORE_UNAVAILABLE";

    /** A delivery that is sent again keeps the reason until it is pushed, so the row does not come and go. */
    private static final String SILENT_STORES = """
            SELECT DISTINCT r.held_store_id::text AS store FROM work_delivery_effect d JOIN factory_run r ON r.run_id = d.run_id
            WHERE d.state IN ('pending', 'publishing') AND d.reason = ? AND r.held_store_id IS NOT NULL ORDER BY store
            """;

    public void collect(Connection c, List<AttentionView> rows) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(SILENT_STORES)) {
            ps.setString(1, WorkDeliveryStores.REASON);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    rows.add(new AttentionView(CODE, Severity.BLOCKING, rs.getString("store"),
                            "A build store gives no answer, so a finished build in it cannot be delivered. An admin can test the"
                                    + " store in Settings, General. The delivery goes on by itself when the store answers.",
                            "/settings/general"));
                }
            }
        }
    }
}
