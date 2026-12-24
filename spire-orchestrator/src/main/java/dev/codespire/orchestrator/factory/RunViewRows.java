package dev.codespire.orchestrator.factory;

import dev.codespire.orchestrator.factory.FactoryRunProjection.RunView;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;

/** One run's whole row as the run page reads it. */
final class RunViewRows {

    private RunViewRows() {
    }

    /** One canonical construction site: no shorter constructor can silently drop detail fields. */
    static RunView read(ResultSet rs, RunSpend spend) throws SQLException {
        return new RunView(rs.getString("run_id"), rs.getString("status"), rs.getString("pushed_ref"),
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
                spend.cost(), spend, RunPlaces.publicationOf(rs), failure(rs), rs.getObject("review_round", Integer.class));
    }

    private static RunFailure failure(ResultSet rs) throws SQLException {
        return RunFailure.of(new RunFailure.Row(rs.getString("run_id"), rs.getString("failure_cause"),
                rs.getString("failure_facts"), RunKind.valueOf(rs.getString("kind")), rs.getString("pushed_ref")));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp at = rs.getTimestamp(column);
        return at == null ? null : at.toInstant();
    }
}
