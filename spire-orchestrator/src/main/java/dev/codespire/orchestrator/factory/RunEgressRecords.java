package dev.codespire.orchestrator.factory;

import dev.codespire.contract.event.RunCredentialObserved;
import dev.codespire.contract.event.RunWorkHeldElsewhere;
import dev.codespire.contract.event.RunWorkStoreUnavailable;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.event.RunReviewArtifact;
import dev.codespire.contract.event.RunWorkArtifact;

import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;

/** The hosts a run asked its proxies for, written by {@link FactoryRunProjection#apply} (V106, V149) and read by its page. */
@ApplicationScoped
public class RunEgressRecords {

    @Inject
    DataSource dataSource;

    /** What the agent opened first, then the model's, each by name. */
    List<RunResult.EgressAttempt> of(String runId) {
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(
                "SELECT host, port, allowed, unreached, source FROM run_egress WHERE run_id = ? ORDER BY source DESC, host, port")) {
            ps.setString(1, runId);
            try (ResultSet rs = ps.executeQuery()) {
                List<RunResult.EgressAttempt> seen = new ArrayList<>();
                while (rs.next()) {
                    seen.add(new RunResult.EgressAttempt(rs.getString(1), rs.getInt(2), rs.getBoolean(3), rs.getBoolean(4), rs.getString(5)));
                }
                return seen;
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to read the egress of " + runId, e);
        }
    }

    private static final String EGRESS = """
            INSERT INTO run_egress (run_id, host, port, allowed, unreached, source)
            SELECT ?, ?, ?, ?, ?, ? WHERE EXISTS (SELECT 1 FROM factory_run WHERE run_id = ?)
            ON CONFLICT (run_id, source, host, port) DO NOTHING
            """;

    /**
     * The hosts the run's agent asked its proxies for, one row per proxy, host and port.
     *
     * <p>A redelivered result writes nothing new: the first sighting stands, so first_seen_at is when the result
     * first arrived. A result for a run this deployment has no row for writes nothing either, rather than failing the
     * handler on the foreign key: the projection's status updates already decline such a run.
     */
    static void record(DataSource dataSource, RunResult result) {
        List<RunResult.EgressAttempt> egress = switch (result) {
            case RunResult.RunFinished finished -> finished.egress();
            case RunResult.RunFailed failed -> failed.egress();
            case RunResult.RunWorkReady ready -> ready.egress();
            case RunWorkArtifact artifact -> artifact.egress();
            case RunReviewArtifact review -> review.egress();
            case RunResult.RunStarted started -> List.of();
            case dev.codespire.contract.event.RunPublicationClaimed observed -> List.of();
            case dev.codespire.contract.event.RunPublicationParked observed -> List.of();
            case RunCredentialObserved observed -> List.of();
            case RunWorkStoreUnavailable delayed -> List.of();
            case RunWorkHeldElsewhere givenBack -> List.of();
        };
        if (egress.isEmpty()) {
            return;
        }
        try (Connection c = dataSource.getConnection(); PreparedStatement ps = c.prepareStatement(EGRESS)) {
            for (RunResult.EgressAttempt attempt : egress) {
                ps.setString(1, result.runId());
                ps.setString(2, attempt.host());
                ps.setInt(3, attempt.port());
                ps.setBoolean(4, attempt.allowed());
                ps.setBoolean(5, attempt.unreached());
                ps.setString(6, attempt.source());
                ps.setString(7, result.runId());
                ps.addBatch();
            }
            ps.executeBatch();
        } catch (SQLException e) {
            throw new IllegalStateException("Failed to record the egress of " + result.runId(), e);
        }
    }
}
