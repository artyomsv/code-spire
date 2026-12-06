package dev.codespire.orchestrator.pipeline;

import dev.codespire.contract.event.IntegrationEvent.AgentsPlanned;
import dev.codespire.orchestrator.repository.AgentFailurePolicy;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** The insert that opens a fan-out (V130): its row and one OUTSTANDING entry per planned agent, on one connection. */
final class AgentFanOutRows {

    private AgentFanOutRows() {
    }

    /** What a fan-out opens with: the plan, the pinned policy, the deadline and the verdicts already sealed. */
    record Opening(AgentsPlanned planned, AgentFailurePolicy policy, Instant deadline, String sealedVerdicts) {
    }

    /** True when this call opened the fan-out; a second open of the same run inserts nothing. */
    static boolean insert(Connection c, Opening opening) throws SQLException {
        if (!insertRow(c, opening)) {
            return false;
        }
        insertCalls(c, opening.planned());
        return true;
    }

    /** The entries: the separate agents, then {@code ""} for the combined group when it has agents. */
    static List<String> entriesOf(AgentsPlanned planned) {
        List<String> entries = new ArrayList<>(planned.separate());
        if (planned.combined()) {
            entries.add("");
        }
        return entries;
    }

    private static boolean insertRow(Connection c, Opening opening) throws SQLException {
        AgentsPlanned planned = opening.planned();
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO review_agent_fanout (review_id, commit_sha, run, pr_id, context_ref, depth, max_repo_agents,
                                                 verdicts, agent_failure, deadline_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?) ON CONFLICT (review_id, commit_sha, run) DO NOTHING
                """)) {
            ps.setString(1, planned.reviewId());
            ps.setString(2, planned.commit());
            ps.setInt(3, planned.run());
            ps.setLong(4, planned.prId());
            ps.setString(5, planned.contextRef());
            ps.setString(6, planned.agents().depth().name());
            ps.setInt(7, planned.agents().maxRepoAgents());
            ps.setString(8, opening.sealedVerdicts());
            ps.setString(9, opening.policy().name());
            ps.setTimestamp(10, Timestamp.from(opening.deadline()));
            return ps.executeUpdate() == 1;
        }
    }

    private static void insertCalls(Connection c, AgentsPlanned planned) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO review_agent_call (review_id, commit_sha, run, agent, state) VALUES (?, ?, ?, ?, 'OUTSTANDING')
                """)) {
            for (String agent : entriesOf(planned)) {
                ps.setString(1, planned.reviewId());
                ps.setString(2, planned.commit());
                ps.setInt(3, planned.run());
                ps.setString(4, agent);
                ps.addBatch();
            }
            ps.executeBatch();
        }
    }
}
