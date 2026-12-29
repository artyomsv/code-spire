package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.factory.FactoryRunProjection.*;
import java.sql.*;
import java.util.Optional;
import javax.sql.DataSource;

record FactoryRunReader(DataSource dataSource) {
    public Optional<RunView> find(String runId) {
        // The credential names WHO paid for this run and how it is billed. Its secret is never
        // selected here; the label, type and auth mode are the operator metadata that name the key.
        String sql = """
                SELECT r.run_id, r.status, r.pushed_ref, r.blocked_changes, r.failure_cause,
                       CASE WHEN starts_with(r.failure_detail, 'PUSH_REJECTED:')
                                  OR starts_with(r.failure_detail, 'PushRefusedException:')
                            THEN 'The forge refused the push.'
                            ELSE r.failure_detail END AS failure_detail, r.failure_facts, r.unit_id,
                       r.pr_url, r.pr_error, r.agent_started_at, r.kind, r.harness, r.model, r.provider_type,
                       r.workspace, r.slug, r.subject, r.attempt, r.base_branch, r.base_commit, r.branch, r.pushed_as,
                       r.review_id, r.review_round, r.finding_ref, r.task_summary, r.started_at, r.ended_at,
                       r.work_item_id, r.checkpoint_head, r.work_ready_at, r.active_wall_seconds,
                       r.step_index, w.step_total, r.held_in, r.held_why, r.held_host, r.asked_store_id,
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
                return Optional.of(RunViewRows.read(rs, spend));
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read run " + runId, e);
        }
    }

}
