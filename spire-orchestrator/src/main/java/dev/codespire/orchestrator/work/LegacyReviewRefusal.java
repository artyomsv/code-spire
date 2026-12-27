package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkControl;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import dev.codespire.encryption.EncryptionService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;

/** The 0.3.6 held publisher wrapped a per-ref refusal in PUBLISHER_FAILED (projected as WORKER_FAILED).
 * Filter the projection in PostgreSQL before checking the original encrypted result and lease. */
@ApplicationScoped
class LegacyReviewRefusal {
    @Inject WorkDelivery deliveries;
    @Inject ObjectMapper mapper;
    @Inject EncryptionService encryption;

    /** Newest first, excluding the request. The caller already locked the matching handed batch. */
    record Evidence(List<WorkItemEvent> span, WorkItemEvent request, WorkControl dispatch) {}

    boolean matches(Connection c, Evidence evidence) throws SQLException {
        var span = evidence.span();
        var request = evidence.request();
        var dispatch = evidence.dispatch();
        if (span.size() < 3 || span.stream().skip(1).anyMatch(WorkReviewFixLifecycle::ends)) return false;
        var item = span.getFirst();
        var refusal = span.get(1);
        var delivery = span.get(2);
        var attempt = item.progress().attemptId();
        if (!"WORK_ITEM_REFUSED".equals(refusal.milestone()) || !"publication_failed".equals(refusal.reason())
                || !"stopped".equals(refusal.workflowStatus()) || !"deliver".equals(refusal.phase())
                || !"PHASE_STARTED".equals(delivery.milestone()) || !"deliver".equals(delivery.phase())
                || !attempt.equals(refusal.progress().attemptId()) || !attempt.equals(delivery.progress().attemptId())
                || span.stream().anyMatch(event -> event.generation() != item.generation())
                || request.control() == null || dispatch.branch() == null || !dispatch.branch().equals(request.control().branch())
                || !dispatch.equals(item.control())) return false;
        var checkpoint = delivery.progress().execution();
        var reviewed = request.progress().execution();
        if (checkpoint == null || !checkpoint.deliverable() || !checkpoint.equals(refusal.progress().execution())
                || !checkpoint.runId().equals(dispatch.runId()) || !checkpoint.build().equals(dispatch.build())
                || !reviewed.pullRequest().equals(checkpoint.pullRequest()) || reviewed.head().equals(checkpoint.head())
                || checkpoint.reviewId() != null || checkpoint.landing() != null) return false;

        return confirmed(c, evidence, delivery);
    }

    private static final String QUERY = """
                SELECT e.result_payload FROM work_run_effect e
                JOIN factory_run r ON r.run_id=e.run_id AND r.work_item_id=e.work_item_id
                    AND r.work_phase_attempt_id=e.attempt_id
                JOIN work_delivery_effect d ON d.run_id=e.run_id AND d.work_item_id=e.work_item_id
                    AND d.generation=e.generation
                JOIN work_phase_attempt a ON a.id=d.attempt_id AND a.work_item_id=d.work_item_id AND a.generation=d.generation
                JOIN work_review_fix f ON f.work_item_id=e.work_item_id AND f.generation=e.generation
                WHERE e.work_item_id=? AND e.generation=? AND e.attempt_id=? AND e.preparation_binding=? AND e.run_id=?
                  AND e.state='sent' AND e.ready_processed AND e.result_processed AND e.result_payload IS NOT NULL
                  AND r.branch=? AND r.checkpoint_head=? AND r.base_commit=f.reviewed_head
                  AND r.status='failed' AND r.ended_at IS NOT NULL AND r.failure_cause='WORKER_FAILED'
                  AND r.pushed_ref IS NULL AND (r.failure_facts::jsonb->>'pushed') IS DISTINCT FROM 'true' AND r.pr_url IS NULL AND r.pr_number IS NULL
                  AND starts_with(r.failure_detail, 'PUSH_REJECTED: PushRefusedException: the forge refused the push: refs/heads/'
                      || r.branch || ': REJECTED_OTHER_REASON (')
                  AND r.failure_detail ~* '\\m(internal error|fatal error in commit_refs_rules)\\M' AND r.failure_detail ~* '\\mcommit_refs_rules\\M'
                  AND f.fix_id=? AND f.note='publication_failed'
                  AND d.attempt_id=? AND a.phase='deliver' AND a.state='completed'
                  AND d.state='refused' AND d.reason='publication_failed' AND d.permit IS NOT NULL
                  AND d.request IS NULL AND d.parked_fix_id IS NULL
                  AND NOT EXISTS (SELECT 1 FROM work_delivery_effect other
                                  WHERE other.run_id=r.run_id AND other.attempt_id<>d.attempt_id)
                FOR UPDATE OF r,d,e
                """;

    private boolean confirmed(Connection c, Evidence evidence, WorkItemEvent delivery) throws SQLException {
        var item = evidence.span().getFirst();
        var attempt = item.progress().attemptId();
        var dispatch = evidence.dispatch();
        var request = evidence.request();
        var checkpoint = delivery.progress().execution();
        try (var ps = c.prepareStatement(QUERY)) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.setObject(3, dispatch.build().buildAttemptId());
            ps.setString(4, dispatch.build().preparationBinding());
            ps.setString(5, dispatch.runId());
            ps.setString(6, dispatch.branch());
            ps.setString(7, checkpoint.head());
            ps.setObject(8, request.progress().attemptId());
            ps.setObject(9, attempt);
            try (var rows = ps.executeQuery()) {
                if (!rows.next()) return false;
                return verified(c, evidence, rows.getBytes(1));
            } catch (IOException | RuntimeException unreadable) {
                // Old ciphertext and decoder errors may contain diagnostics. Neither authorizes a replacement.
                return false;
            }
        }
    }

    private boolean verified(Connection c, Evidence evidence, byte[] payload) throws IOException, SQLException {
        var checkpoint = evidence.span().get(2).progress().execution();
        var reviewed = evidence.request().progress().execution();
        var attempt = evidence.span().getFirst().progress().attemptId();
        var dispatch = evidence.dispatch();
        var command = deliveries.storedCommand(c, attempt);
        if (command == null || !checkpoint.runId().equals(command.runId())) return false;
        var permit = command.permit();
        if (permit.reviewFix() || !attempt.equals(permit.deliveryAttemptId())
                || !checkpoint.build().equals(permit.work()) || !checkpoint.head().equals(permit.head())
                || !reviewed.head().equals(permit.expectedRemoteHead())) return false;
        var result = mapper.readValue(encryption.decrypt(payload,
                "work-run-result:" + checkpoint.runId()), RunResult.class);
        return result instanceof RunResult.RunFailed failed && checkpoint.runId().equals(failed.runId())
                && (failed.facts() == null || !Boolean.TRUE.equals(failed.facts().pushed()))
                && "PUBLISHER_FAILED".equals(failed.cause()) && failed.detail() != null
                && failed.detail().matches("(?is).*\\b(internal error|fatal error in commit_refs_rules)\\b.*")
                && failed.detail().matches("(?is).*\\bcommit_refs_rules\\b.*")
                && failed.detail().startsWith("PUSH_REJECTED: PushRefusedException: the forge refused the push: refs/heads/"
                        + dispatch.branch() + ": REJECTED_OTHER_REASON (");
    }
}
