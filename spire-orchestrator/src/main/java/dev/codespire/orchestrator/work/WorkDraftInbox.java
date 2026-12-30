package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.orchestrator.work.WorkDraftTransitions.DraftResult;
import dev.codespire.orchestrator.policy.RunFailurePolicy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Result deduplication and acknowledgement under the draft item's lock. */
final class WorkDraftInbox {
    private static final Set<String> APPLIED_RESULTS = Set.of(
            "DRAFT_RUN_FAILED", "DRAFT_ARTIFACT_WRITTEN", "DRAFT_INVALID", "DRAFT_ARTIFACT_REFUSED");

    private WorkDraftInbox() {}

    static boolean processed(Connection c, UUID attempt) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT result_processed FROM work_prepare_effect WHERE attempt_id=? FOR UPDATE")) {
            ps.setObject(1, attempt);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) throw new IllegalStateException("Missing draft effect");
                return rs.getBoolean(1);
            }
        }
    }

    /** Older inboxes could crash after the decision committed but before acknowledgement. */
    static boolean previouslyApplied(List<EventEnvelope> history, UUID attempt) {
        return history.stream().map(EventEnvelope::payload).map(WorkItemEvent.class::cast)
                .anyMatch(event -> attempt.equals(event.progress().attemptId()) && APPLIED_RESULTS.contains(event.milestone()));
    }

    /** Commit the inbox outcome with the decision and usage. */
    static void acknowledge(Connection c, DraftResult result, WorkItemTransitions.Outcome outcome) throws SQLException {
        RunFailurePolicy.Outcome failure = result.result() instanceof RunResult.RunFailed failed
                ? RunFailurePolicy.classify(failed.cause()) : null;
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_prepare_effect SET result_processed=true,state=?,reason=?,updated_at=now(),
                       failure_cause=COALESCE(failure_cause,?),failure_transient=COALESCE(failure_transient,?)
                 WHERE attempt_id=? AND NOT result_processed
                """)) {
            ps.setString(1, outcome.status() == 200 ? "done" : "refused");
            ps.setString(2, outcome.status() == 200 ? null : outcome.reason());
            ps.setString(3, failure == null ? null : failure.cause().name());
            ps.setObject(4, failure == null ? null : failure.transientFailure(), java.sql.Types.BOOLEAN);
            ps.setObject(5, result.attempt());
            if (ps.executeUpdate() != 1) throw new IllegalStateException("Could not acknowledge draft result");
        }
    }
}
