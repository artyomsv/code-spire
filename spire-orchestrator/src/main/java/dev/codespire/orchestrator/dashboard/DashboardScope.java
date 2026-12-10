package dev.codespire.orchestrator.dashboard;

import java.sql.PreparedStatement;
import java.sql.SQLException;

/**
 * Which repository, or all of them. A registered repository is named by {@code repositoryId}; the coordinates name
 * only rows recorded before registration (whose id is null).
 */
public record DashboardScope(String providerType, String workspace, String slug, String repositoryId) {

    static final DashboardScope ALL = new DashboardScope(null, null, null, null);

    boolean all() {
        return workspace == null && repositoryId == null;
    }

    /** The SQL condition on alias {@code a} (a review_status or factory_run row); bound by {@link #bind}. */
    String condition(String a) {
        if (all()) {
            return "";
        }
        if (repositoryId != null) {
            return " AND " + a + ".repository_id = CAST(? AS uuid) ";
        }
        return " AND " + a + ".repository_id IS NULL AND " + a + ".provider_type = ? AND " + a + ".workspace = ?"
                + " AND " + a + ".slug = ? ";
    }

    int bind(PreparedStatement ps, int start) throws SQLException {
        int i = start;
        if (repositoryId != null) {
            ps.setString(i++, repositoryId);
        } else if (!all()) {
            ps.setString(i++, providerType);
            ps.setString(i++, workspace);
            ps.setString(i++, slug);
        }
        return i;
    }
}
