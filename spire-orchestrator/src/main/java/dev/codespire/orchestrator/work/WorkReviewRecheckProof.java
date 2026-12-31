package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.RunFailureFacts;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkControl;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import dev.codespire.encryption.EncryptionService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/** Evidence locked both before a checks-left Recheck and before it can replace the original repair. */
@ApplicationScoped
class WorkReviewRecheckProof {
    @Inject WorkReviewFixRows rows;
    @Inject EncryptionService encryption;
    @Inject ObjectMapper mapper;

    UUID verify(Connection c, List<EventEnvelope> history, String review) throws SQLException {
        List<WorkItemEvent> facts = WorkReviewRecheckHistory.original(history);
        if (facts.isEmpty()) return null;
        WorkItemEvent item = facts.getLast();
        WorkItemEvent request = WorkReviewFixLifecycle.request(facts);
        WorkProgress progress = item.progress();
        if (request == null || !sameItem(item, request) || progress.attemptId() == null || !"review".equals(request.progress().attemptPhase())
                || !"completed".equals(request.progress().attemptState())
                || !"build".equals(progress.attemptPhase()) || !"completed".equals(progress.attemptState())
                || !WorkReview.reviewAuto(item) || !progress.execution().equals(request.progress().execution())
                || request.control() == null
                || item.preparation() == null || !item.preparation().equals(request.preparation())) return null;
        List<WorkItemEvent> span = facts.reversed().stream().skip(1).takeWhile(e -> e != request).toList();
        if (span.stream().anyMatch(e -> !"build".equals(e.phase()) || WorkReviewFixLifecycle.ends(e))) return null;
        List<WorkItemEvent> claims = span.stream().filter(e -> "BUILD_DISPATCH_CLAIMED".equals(e.milestone())).toList();
        if (claims.size() != 1) return null;
        WorkItemEvent claim = claims.getFirst();
        if (!sameItem(item, claim) || !validDispatch(item, request, claim)) return null;
        UUID fix = request.progress().attemptId();
        return confirmed(c, new Batch(item, review, fix)) ? fix : null;
    }

    private static boolean sameItem(WorkItemEvent item, WorkItemEvent event) {
        return item.workItemId().equals(event.workItemId()) && item.generation() == event.generation()
                && item.repositoryId().equals(event.repositoryId()) && item.authority().sameDecisionAuthority(event.authority());
    }

    private static boolean validDispatch(WorkItemEvent item, WorkItemEvent request, WorkItemEvent claim) {
        WorkProgress progress = item.progress();
        WorkControl dispatch = claim.control();
        return dispatch != null && dispatch.branch() != null && dispatch.build() != null && dispatch.equals(item.control())
                && "build".equals(claim.progress().attemptPhase()) && "started".equals(claim.progress().attemptState())
                && progress.execution().equals(claim.progress().execution()) && item.preparation().equals(claim.preparation())
                && progress.attemptId().equals(claim.progress().attemptId())
                && progress.attemptId().equals(dispatch.build().buildAttemptId())
                && item.workItemId().equals(dispatch.build().workItemId()) && item.generation() == dispatch.build().generation()
                && item.preparation().binding().equals(dispatch.build().preparationBinding())
                && dispatch.branch().equals(request.control().branch());
    }

    private record Batch(WorkItemEvent item, String review, UUID fix) {}

    // HeldResults emits this exact detail. Other publisher failures can include a push attempt.
    static final String NO_CHECKPOINT = "The held build produced no observed checkpoint";
    static final String FAILED_RUN = """
            r.kind='BUILD' AND r.status='failed' AND r.ended_at IS NOT NULL AND r.failure_cause='WORKER_FAILED'
            AND r.failure_detail=? AND r.work_ready_at IS NULL AND r.checkpoint_head IS NULL
            AND r.pushed_ref IS NULL AND r.pr_number IS NULL AND r.pr_url IS NULL
            AND r.unpublished_attempt_id IS NULL
            """;

    private static final String HELD = """
            e.ready_processed AND e.ready_payload IS NOT NULL
            AND r.work_ready_at IS NOT NULL AND r.checkpoint_head IS NOT NULL
            AND ((r.status='awaiting_delivery' AND e.result_payload IS NULL AND r.failure_cause IS NULL)
              OR (r.status='cancelled' AND r.failure_cause='CANCELLED' AND e.result_processed AND e.result_payload IS NOT NULL))
            AND EXISTS (SELECT FROM work_run_hold_outbox h WHERE h.run_id=e.run_id AND h.build_attempt_id=a.id
                AND h.work_item_id=e.work_item_id AND h.generation=e.generation AND h.preparation_binding=e.preparation_binding
                FOR UPDATE OF h)
            """;

    private static final String FAILED = FAILED_RUN + """
            AND e.result_processed AND e.result_payload IS NOT NULL AND NOT e.ready_processed AND e.ready_payload IS NULL
            AND NOT EXISTS (SELECT FROM work_run_hold_outbox h WHERE h.run_id=e.run_id)
            """;

    private static final String QUERY = """
                SELECT f.left_targets,f.target_count,e.ready_payload,e.result_payload,r.checkpoint_head,r.status,r.failure_facts
                  FROM work_review_fix f
                  JOIN work_run_effect e USING (work_item_id,generation)
                  JOIN work_phase_attempt a ON a.id=e.attempt_id AND a.work_item_id=e.work_item_id AND a.generation=e.generation
                  JOIN work_phase_attempt original ON original.id=f.fix_id AND original.work_item_id=f.work_item_id
                       AND original.generation=f.generation AND original.phase='review' AND original.state='completed'
                  JOIN factory_run r ON r.run_id=e.run_id AND r.work_phase_attempt_id=a.id AND r.work_item_id=e.work_item_id
                 WHERE f.fix_id=? AND f.work_item_id=? AND f.generation=? AND f.review_id=? AND f.pr_number=? AND f.reviewed_head=?
                   AND f.state='handed' AND NOT f.superseded AND f.reason='review_fix_checks_left' AND f.left_targets IS NOT NULL
                   AND f.fixed_head IS NULL AND f.target_kind='checks' AND NOT f.repairs_conflict
                   AND NOT EXISTS (SELECT FROM factory_run other WHERE other.run_id<>r.run_id AND other.started_at>=f.created_at
                       AND (other.work_item_id=f.work_item_id OR other.review_id=f.review_id AND other.kind='FIX')
                       AND (other.pushed_ref IS NOT NULL OR other.failure_facts::jsonb->>'pushed'='true'
                            OR other.status IN ('queued','running','dispatch_uncertain','awaiting_delivery'))
                       AND NOT (other.kind='FIX' AND (""" + StaleManualFixes.STALE + """
                       )))
                   AND a.id=? AND a.phase='build' AND a.state='completed'
                   AND e.run_id=? AND e.preparation_binding=? AND e.state='sent'
                   AND r.branch=? AND r.repository_id=? AND r.base_commit=f.reviewed_head AND r.pushed_ref IS NULL
                   AND EXISTS (SELECT FROM review_status s WHERE s.review_id=f.review_id AND s.source_branch=r.branch
                       AND s.pr_id=f.pr_number AND s.repository_id=r.repository_id AND s.commit_sha=f.reviewed_head)
                   AND NOT EXISTS (SELECT FROM work_review_fix later WHERE later.work_item_id=f.work_item_id
                       AND later.generation=f.generation AND later.fix_id<>f.fix_id AND NOT later.superseded
                       AND later.created_at>=f.created_at)
                   AND NOT EXISTS (SELECT FROM work_delivery_effect d WHERE d.run_id=e.run_id
                       OR (d.work_item_id=e.work_item_id AND d.state NOT IN ('delivered','refused')))
                   AND NOT EXISTS (SELECT FROM work_review_fix other WHERE other.review_id=f.review_id AND other.state='fixing')
                   AND NOT EXISTS (SELECT FROM work_run_effect other WHERE other.work_item_id=e.work_item_id
                       AND other.generation=e.generation AND other.attempt_id<>a.id AND other.created_at>=f.created_at)
                """ + " AND ((" + HELD + ") OR (" + FAILED + ")) FOR UPDATE OF f,e,a,original,r";

    private boolean confirmed(Connection c, Batch batch) throws SQLException {
        WorkItemEvent item = batch.item();
        WorkControl dispatch = batch.item().control();
        try (PreparedStatement ps = c.prepareStatement(QUERY)) {
            ps.setObject(1, batch.fix());
            ps.setString(2, item.workItemId());
            ps.setLong(3, item.generation());
            ps.setString(4, batch.review());
            ps.setLong(5, item.progress().execution().pullRequest().number());
            ps.setString(6, item.progress().execution().head());
            ps.setObject(7, dispatch.build().buildAttemptId());
            ps.setString(8, dispatch.runId());
            ps.setString(9, dispatch.build().preparationBinding());
            ps.setString(10, dispatch.branch());
            ps.setObject(11, item.repositoryId());
            ps.setString(12, NO_CHECKPOINT);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && matches(rs, batch, rows.stored(c, batch.fix(), false));
            } catch (IOException | RuntimeException unreadable) {
                return false;
            }
        }
    }

    private boolean matches(ResultSet rs, Batch batch, WorkReviewFixRows.Stored stored) throws SQLException, IOException {
        UUID fix = batch.fix();
        WorkControl dispatch = batch.item().control();
        List<WorkReviewFixPrompt.Left> left = mapper.readValue(encryption.decrypt(rs.getBytes("left_targets"), "work-review-fix-left:" + fix),
                new TypeReference<List<WorkReviewFixPrompt.Left>>() {});
        if (left.isEmpty() || !checks(stored.targets(), rs.getInt("target_count"))) return false;
        if ("failed".equals(rs.getString("status"))) {
            WorkReviewFixReport report = failure(rs, dispatch.runId(), stored);
            return report != null && "review_fix_checks_left".equals(report.reason()) && left.equals(report.left());
        }
        return held(rs, dispatch, left);
    }

    private static boolean checks(List<WorkReviewFixPrompt.Target> targets, int count) {
        if (targets.size() != count || count == 0) return false;
        for (int i = 0; i < count; i++) {
            WorkReviewFixPrompt.Target target = targets.get(i);
            // A failed gate can include commit statuses alongside check runs.
            if (target.equals(WorkReviewFixPrompt.status(i + 1, target.message()))) continue;
            if (target.number() != i + 1 || !("check:" + target.number()).equals(target.key())
                    || !target.blocking() || !"BLOCKER".equals(target.severity()) || target.threadRef() != null) return false;
        }
        return true;
    }

    private WorkReviewFixReport failure(ResultSet rs, String run, WorkReviewFixRows.Stored stored) throws IOException, SQLException {
        byte[] payload = rs.getBytes("result_payload");
        if (!(result(payload, "work-run-result:" + run) instanceof RunResult.RunFailed failed)
                || !run.equals(failed.runId()) || !"PUBLISHER_FAILED".equals(failed.cause())
                || !NO_CHECKPOINT.equals(failed.detail()) || !failed.usageIsKnown()
                || failed.unpublishedAttemptId() != null) return null;
        RunFailureFacts facts = RunFailureFacts.orNone(failed.facts());
        String projected = rs.getString("failure_facts");
        if (!Boolean.FALSE.equals(facts.pushed()) || facts.saysBeforeStart()
                || projected == null || !facts.equals(mapper.readValue(projected, RunFailureFacts.class))) return null;
        return WorkReviewFixReport.of(stored, stored.reviewedHead(),
                new WorkReviewFixReport.Told(failed.stepSummary(), false, false, null));
    }

    private boolean held(ResultSet rs, WorkControl dispatch, List<WorkReviewFixPrompt.Left> left)
            throws SQLException, IOException {
        String run = dispatch.runId();
        if ("cancelled".equals(rs.getString("status"))
                && (!(result(rs.getBytes("result_payload"), "work-run-result:" + run) instanceof RunResult.RunFailed failed)
                || !run.equals(failed.runId()) || !"CANCELLED".equals(failed.cause()))) return false;
        return result(rs.getBytes("ready_payload"), "work-run-ready:" + run) instanceof RunResult.RunWorkReady ready
                && run.equals(ready.runId()) && dispatch.build().equals(ready.work()) && ready.head().equals(rs.getString("checkpoint_head"))
                && left.equals(WorkReviewFixPrompt.checksLeft(ready.stepSummary(), rs.getInt("target_count")));
    }

    private RunResult result(byte[] payload, String binding) throws IOException {
        return mapper.readValue(encryption.decrypt(payload, binding), RunResult.class);
    }
}
