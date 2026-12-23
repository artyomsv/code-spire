package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.factory.FactoryRunProjection.*;
import java.sql.*;
import java.util.Optional;
import javax.sql.DataSource;
import static dev.codespire.orchestrator.factory.FactoryRunProjection.instant;

record FactoryRunReader(DataSource dataSource) {
    public Optional<RunView> find(String runId) {
        // The credential names WHO paid for this run and how it is billed. Its secret is never
        // selected here; the label, type and auth mode are the operator metadata that name the key.
        String sql = """
                SELECT r.status, r.pushed_ref, r.blocked_changes, r.failure_cause,
                       CASE WHEN starts_with(r.failure_detail, 'PUSH_REJECTED:')
                                  OR starts_with(r.failure_detail, 'PushRefusedException:')
                            THEN 'The forge refused the push.'
                            ELSE r.failure_detail END AS failure_detail, r.unit_id,
                       r.pr_url, r.pr_error, r.agent_started_at, r.kind, r.harness, r.model, r.provider_type,
                       r.workspace, r.slug, r.subject, r.attempt, r.base_branch, r.base_commit, r.branch, r.pushed_as,
                       r.review_id, r.finding_ref, r.task_summary, r.started_at, r.ended_at,
                       r.work_item_id, r.checkpoint_head, r.work_ready_at, r.active_wall_seconds,
                       r.step_index, w.step_total,
                       h.label AS credential_label, h.type AS credential_type, h.auth_mode AS credential_auth_mode
                  FROM factory_run r
                  LEFT JOIN harness_credential h ON h.id = r.harness_credential_id
                  LEFT JOIN work_item w ON w.id = r.work_item_id
                 WHERE r.run_id = ?
                """;
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(sql)) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return Optional.empty();
                }
                // PgJDBC keeps each PreparedStatement's ResultSet independent. The spend query
                // deliberately shares this connection without advancing or replacing rs.
                RunSpend spend = RunSpendReader.read(c, runId);
                return Optional.of(readView(runId, rs, spend));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read run " + runId, e);
        }
    }

    /** One canonical construction site: no shorter constructor can silently drop detail fields. */
    private static RunView readView(String runId, ResultSet rs, RunSpend spend) throws SQLException {
        return new RunView(runId, rs.getString("status"), rs.getString("pushed_ref"),
                BlockedChanges.fromJson(rs.getString("blocked_changes")),
                rs.getString("failure_cause"), rs.getString("failure_detail"),
                rs.getString("unit_id"), rs.getString("pr_url"), rs.getString("pr_error"),
                instant(rs, "agent_started_at"), rs.getString("kind"), rs.getString("harness"),
                rs.getString("model"), rs.getString("credential_label"), rs.getString("credential_type"),
                rs.getString("credential_auth_mode"), rs.getString("provider_type"), rs.getString("workspace"),
                rs.getString("slug"), rs.getString("subject"), rs.getInt("attempt"),
                rs.getString("base_branch"), rs.getString("base_commit"), rs.getString("branch"),
                rs.getString("pushed_as"), rs.getString("review_id"), rs.getString("finding_ref"),
                rs.getString("task_summary"), instant(rs, "started_at"), instant(rs, "ended_at"),
                spend.cost(), spend, publicationOf(rs));
    }

    static RunPublication publicationOf(ResultSet rs) throws SQLException {
        String item=rs.getString("work_item_id");
        return item==null?null:new RunPublication(item,rs.getString("checkpoint_head"),instant(rs,"work_ready_at"),rs.getObject("active_wall_seconds",Long.class),
                stepIndexOf(rs),stepIndexOf(rs)==null?null:rs.getObject("step_total",Integer.class));
    }

    /** The plan step a run built, read once as a nullable column: getInt would turn "no step" into step 1. */
    private static Integer stepIndexOf(ResultSet rs) throws SQLException {
        return rs.getObject("step_index",Integer.class);
    }
}
