package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.event.RunResult;
import dev.codespire.contract.work.WorkControl;
import dev.codespire.contract.work.WorkExecution;
import dev.codespire.contract.work.WorkItemEvent;
import dev.codespire.contract.work.WorkItemLifecycle;
import dev.codespire.contract.work.WorkPreparation;
import dev.codespire.contract.work.WorkProgress;
import dev.codespire.contract.work.WorkReviewFixLifecycle;
import dev.codespire.contract.work.WorkStepLifecycle;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.work.WorkItemTransitions.Outcome;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** A Recheck of a completed checks-left build. Keep the old head occupied through the unlocked forge reads. */
@ApplicationScoped
class WorkReviewRecheck {
    /** What may stand after a hand-off while the item still waits in it: a policy save, and a raise of its limits. */
    private static final Set<String> KEEPS_HAND_OFF = Set.of("POLICY_OBSERVED", "POLICY_CLAMPED", "LIMITS_RAISED");

    @Inject WorkReviewStatusReader statuses;
    @Inject WorkReviewFixRows rows;
    @Inject EncryptionService encryption;
    @Inject ObjectMapper mapper;
    @Inject WorkItemTransitions transitions;
    @Inject WorkClock clock;

    /**
     * Why a recheck may not continue this item: it stopped or is running, so only readmission may; or land handed it
     * over, where only Retry land goes on, with a note and the verified head (A3). Null when it may.
     */
    static Outcome refusal(WorkItemEvent item) {
        if (left(item)) return new Outcome(409, "work_item_changed", item);
        if (Set.of("active", "waiting_approval", "not_eligible", "stopped", "failed", "retired", "suspended", "completed")
                .contains(item.workflowStatus()))
            return new Outcome(409, "explicit_readmission_required", item);
        if (WorkItemLifecycle.landHandedOver(item)) return new Outcome(409, "retry_land_required", item);
        // A plan whose every step was empty has nothing left to build: a recheck would start a step past its end.
        if (WorkStepLifecycle.NO_CHANGE.equals(item.reason())) return new Outcome(409, "explicit_readmission_required", item);
        return null;
    }

    Outcome resume(WorkItemEvent seen, long revision, WorkItemTransitions.Observation observed) {
        return transitions.underLock(seen.workItemId(), (c, history, item) -> {
            if (revision != history.size() || !seen.equals(item)) return new Outcome(409, "work_item_changed", item);
            if (!transitions.current(c, observed) || observed.evidence().failure() != null
                    || observed.artifacts().failure() != null || item.preparation() == null || !item.preparation().equals(observed.preparation()))
                return new Outcome(503, "authority_changed_during_read", item);
            return restart(c, history, observed);
        });
    }

    /**
     * Starts the review again, for the repair of the checks that were left. The caller holds the item lock and has compared
     * the revision, the authority and the preparation with what it read.
     */
    Outcome restart(Connection c, List<EventEnvelope> history, WorkItemTransitions.Observation observed) throws SQLException, IOException {
        WorkItemEvent item = last(history);
        WorkItemEvent checked = item.decision(observed.policy().revision(), WorkItemTransitions.authority(observed.source()),
                transitions.select(observed, item), item.phase(), item.workflowStatus(), item.reason(),
                "POLICY_CHECKED", item.gate(), item.progress());
        if (!WorkReview.reviewAuto(checked)) return new Outcome(409, "review_fix_not_auto", item);
        String limit = item.progress().limitReachedKeepingExecution(checked.policy().limits());
        if (limit != null) return new Outcome(409, "review_fix_item_limit_reached", limit, item);
        WorkItemEvent next = transitions.enterPrepared(c, history, checked, false, clock.now(),
                WorkItemTransitions.entryMode(history), observed.artifacts());
        String cause = authorize(c, history, new Command(observed, next));
        if (cause == null) return new Outcome(409, "review_fix_already_made", item);
        WorkItemEvent started = transitions.decide(c, new WorkItemTransitions.Decision(history, next, cause));
        return new Outcome(200, started.reason(), started);
    }

    private record Command(WorkItemTransitions.Observation observed, WorkItemEvent next) {}

    static boolean left(WorkItemEvent item) {
        return "review_fix_checks_left".equals(item.reason()) && waitsInHandOff(item);
    }

    private static boolean waitsInHandOff(WorkItemEvent item) {
        return WorkReviewFixLifecycle.handedOver(item) && (WorkReviewFixLifecycle.REVIEW_FIX_HANDED.equals(item.milestone())
                || KEEPS_HAND_OFF.contains(item.milestone()));
    }

    private static boolean candidate(WorkItemEvent item) {
        return left(item) || waitsInHandOff(item)
                && ("review_fix_checks_insufficient".equals(item.reason()) || "review_fix_checks_unlocated".equals(item.reason()));
    }

    static boolean retry(WorkItemEvent item, WorkItemStore store) {
        return candidate(item) && retry(store.history(item.workItemId()));
    }

    /** Whether a Recheck of the item may repair the checks that were left. */
    static boolean retry(List<EventEnvelope> history) {
        WorkItemEvent item = last(history);
        return left(item) || candidate(item) && start(history) >= 0;
    }

    /** The history up to the hand-off the item still waits in, without the later events that only observed or raised its policy. */
    static List<EventEnvelope> handed(List<EventEnvelope> history) {
        int size = history.size();
        while (size > 1 && keepsPlace((WorkItemEvent) history.get(size - 2).payload(), (WorkItemEvent) history.get(size - 1).payload())) size--;
        return history.subList(0, size);
    }

    private static boolean keepsPlace(WorkItemEvent before, WorkItemEvent event) {
        return KEEPS_HAND_OFF.contains(event.milestone()) && before.generation() == event.generation()
                && before.phase().equals(event.phase()) && before.workflowStatus().equals(event.workflowStatus())
                && Objects.equals(before.reason(), event.reason())
                && Objects.equals(before.progress().attemptId(), event.progress().attemptId())
                && Objects.equals(before.progress().execution(), event.progress().execution())
                && Objects.equals(before.preparation(), event.preparation());
    }

    private static WorkItemEvent last(List<EventEnvelope> history) {
        return (WorkItemEvent) history.getLast().payload();
    }

    /** Follow only explicit attempts ending without a batch. Re-prove the original build on each command. */
    private static List<WorkItemEvent> original(List<EventEnvelope> history) {
        WorkItemEvent current = last(history);
        history = handed(history);
        WorkItemEvent prior = last(history);
        if (!prior.authority().sameDecisionAuthority(current.authority())) return List.of();
        while (!left(prior)) {
            int index = start(history);
            if (index < 1 || !candidate(prior)) return List.of();
            index = revisionBefore(history, index);
            if (index == 0) return List.of();
            history = handed(history.subList(0, index));
            prior = last(history);
            if (prior.generation() != current.generation() || !prior.authority().sameDecisionAuthority(current.authority())
                    || !current.progress().execution().equals(prior.progress().execution())
                    || !current.preparation().equals(prior.preparation())) return List.of();
        }
        return WorkItemTransitions.facts(history);
    }

    /** Correlate only this explicit review start with the revision it consumed and the skipped review it saw. */
    private String authorize(Connection c, List<EventEnvelope> history, Command command) throws SQLException {
        List<WorkItemEvent> facts = WorkItemTransitions.facts(history);
        WorkItemTransitions.Observation observed = command.observed();
        WorkItemEvent next = command.next();
        WorkItemEvent item = facts.getLast();
        WorkExecution execution = item.progress().execution();
        if (!"PHASE_STARTED".equals(next.milestone()) || !"review".equals(next.phase()) || !WorkReview.reviewAuto(next)
                || execution == null || execution.pullRequest() == null || !execution.equals(next.progress().execution())
                || !item.repositoryId().equals(observed.source().repositoryId())
                || !item.authority().sameDecisionAuthority(next.authority())) return null;
        String review = ReviewIds.reviewId(observed.source().repository(), execution.pullRequest().number());
        WorkReviewFixRows.lock(c, review);
        WorkReviewStatusReader.Observation status = statuses.locked(c, item);
        if (!review.equals(status.review()) || !status.open()) return null;
        if (status.reason() == null) return "review-resume:" + next.progress().attemptId();
        if (!"review_skipped".equals(status.reason())
                || status.runToken() == null || status.round() < 1 || WorkReviewFixRows.manualFixHolds(c, review)
                || proof(c, history, review) == null) return null;
        return correlation(facts.size(), status);
    }

    private static String correlation(int revision, WorkReviewStatusReader.Observation status) {
        return "checks-recheck:" + revision + ":" + status.round() + ":" + WorkPreparation.digest(status.runToken());
    }

    /** Index of the explicit review start. A later attempt never inherits its authorization. */
    static int start(List<EventEnvelope> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            EventEnvelope event = history.get(i);
            if ("PHASE_STARTED".equals(((WorkItemEvent) event.payload()).milestone()))
                return event.correlationId() != null && event.correlationId().startsWith("checks-recheck:") ? i : -1;
        }
        return -1;
    }

    /** The revision the review start at {@code start} was decided on: without the POLICY_CLAMPED written with it. */
    private static int revisionBefore(List<EventEnvelope> history, int start) {
        int revision = start;
        while (revision > 0 && "POLICY_CLAMPED".equals(((WorkItemEvent) history.get(revision - 1).payload()).milestone())) revision--;
        return revision;
    }

    /** Called under the item, review round and manual-fix locks, after the ordinary fresh gate decision. */
    boolean replace(Connection c, List<EventEnvelope> history, WorkReviewFixes.CheckRepair repair) throws SQLException {
        int start = start(history);
        if (start < 0) return true;
        List<WorkItemEvent> facts = WorkItemTransitions.facts(history);
        WorkItemEvent current = facts.getLast();
        EventEnvelope event = history.get(start);
        // The start counted a policy save and a raise after the hand-off, so its correlation is compared before they are dropped.
        int revision = revisionBefore(history, start);
        if (revision == 0) return false;
        List<EventEnvelope> place = handed(history.subList(0, revision));
        WorkItemEvent handed = last(place);
        WorkReviewStatusReader.Observation status = statuses.locked(c, current);
        if (!candidate(handed) || !WorkReview.sameAttempt(facts.get(start), current) || !activeReview(c, current)
                || !handed.progress().execution().equals(current.progress().execution())
                || !handed.authority().sameDecisionAuthority(current.authority())
                || status.runToken() == null || !event.correlationId().equals(correlation(revision, status))
                || !repair.reviewId().equals(status.review()) || !"review_skipped".equals(status.reason()) || !status.open()
                || repair.base() != null || !repair.checksLocated()
                || current.progress().limitReachedKeepingExecution(current.policy().limits()) != null) return false;
        UUID fix = proof(c, place, repair.reviewId());
        if (fix == null) return false;
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_review_fix SET superseded=true,updated_at=now()
                 WHERE fix_id=? AND state='handed' AND reason='review_fix_checks_left' AND NOT superseded
                """)) {
            ps.setObject(1, fix);
            return ps.executeUpdate() == 1;
        }
    }

    private static boolean activeReview(Connection c, WorkItemEvent item) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT 1 FROM work_phase_attempt WHERE id=? AND work_item_id=? AND generation=?
                  AND phase='review' AND state='started' FOR UPDATE
                """)) {
            ps.setObject(1, item.progress().attemptId());
            ps.setString(2, item.workItemId());
            ps.setLong(3, item.generation());
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    private UUID proof(Connection c, List<EventEnvelope> history, String review) throws SQLException {
        List<WorkItemEvent> facts = original(history);
        if (facts.isEmpty()) return null;
        WorkItemEvent item = facts.getLast();
        WorkItemEvent request = WorkReviewFixLifecycle.request(facts);
        WorkProgress progress = item.progress();
        if (request == null || progress.attemptId() == null || !"review".equals(request.progress().attemptPhase())
                || !"completed".equals(request.progress().attemptState())
                || !"build".equals(progress.attemptPhase()) || !"completed".equals(progress.attemptState())
                || !WorkReview.reviewAuto(item) || !progress.execution().equals(request.progress().execution())
                || !request.authority().sameDecisionAuthority(item.authority()) || request.control() == null
                || item.preparation() == null || !item.preparation().equals(request.preparation())) return null;
        List<WorkItemEvent> span = facts.reversed().stream().skip(1).takeWhile(e -> e != request).toList();
        if (span.stream().anyMatch(e -> !"build".equals(e.phase()) || WorkReviewFixLifecycle.ends(e))) return null;
        List<WorkItemEvent> claims = span.stream().filter(e -> "BUILD_DISPATCH_CLAIMED".equals(e.milestone())).toList();
        if (claims.size() != 1) return null;
        WorkItemEvent claim = claims.getFirst();
        WorkControl dispatch = claim.control();
        if (dispatch == null || dispatch.branch() == null || dispatch.build() == null || !dispatch.equals(item.control())
                || !progress.execution().equals(claim.progress().execution()) || !item.preparation().equals(claim.preparation())
                || !progress.attemptId().equals(claim.progress().attemptId())
                || !progress.attemptId().equals(dispatch.build().buildAttemptId())
                || !item.workItemId().equals(dispatch.build().workItemId()) || item.generation() != dispatch.build().generation()
                || !item.preparation().binding().equals(dispatch.build().preparationBinding())
                || !dispatch.branch().equals(request.control().branch())) return null;
        UUID fix = request.progress().attemptId();
        return held(c, new Batch(item, review, fix, dispatch)) ? fix : null;
    }

    private record Batch(WorkItemEvent item, String review, UUID fix, WorkControl dispatch) {}

    private static final String HELD = """
                SELECT f.left_targets,f.target_count,e.ready_payload,e.result_payload,r.checkpoint_head,r.status
                  FROM work_review_fix f
                  JOIN work_run_effect e USING (work_item_id,generation)
                  JOIN work_phase_attempt a ON a.id=e.attempt_id AND a.work_item_id=e.work_item_id AND a.generation=e.generation
                  JOIN work_phase_attempt original ON original.id=f.fix_id AND original.work_item_id=f.work_item_id
                       AND original.generation=f.generation AND original.phase='review' AND original.state='completed'
                  JOIN factory_run r ON r.run_id=e.run_id AND r.work_phase_attempt_id=a.id AND r.work_item_id=e.work_item_id
                  JOIN work_run_hold_outbox h ON h.run_id=e.run_id AND h.build_attempt_id=a.id
                       AND h.work_item_id=e.work_item_id AND h.generation=e.generation AND h.preparation_binding=e.preparation_binding
                 WHERE f.fix_id=? AND f.work_item_id=? AND f.generation=? AND f.review_id=? AND f.pr_number=? AND f.reviewed_head=?
                   AND f.state='handed' AND NOT f.superseded AND f.reason='review_fix_checks_left' AND f.left_targets IS NOT NULL
                   AND f.fixed_head IS NULL AND f.target_kind='checks' AND f.base_tip IS NULL
                   AND NOT EXISTS (SELECT FROM factory_run other WHERE other.run_id<>r.run_id AND other.started_at>=f.created_at
                       AND (other.work_item_id=f.work_item_id OR other.review_id=f.review_id AND other.kind='FIX')
                       AND (other.pushed_ref IS NOT NULL OR other.status IN ('queued','running','dispatch_uncertain','awaiting_delivery'))
                       AND NOT (other.kind='FIX' AND (""" + StaleManualFixes.STALE + """
                       )))
                   AND a.id=? AND a.phase='build' AND a.state='completed'
                   AND e.run_id=? AND e.preparation_binding=? AND e.state='sent' AND e.ready_processed AND e.ready_payload IS NOT NULL
                   AND r.branch=? AND r.repository_id=? AND r.base_commit=f.reviewed_head AND r.pushed_ref IS NULL
                   AND EXISTS (SELECT FROM review_status s WHERE s.review_id=f.review_id AND s.source_branch=r.branch
                       AND s.pr_id=f.pr_number AND s.repository_id=r.repository_id AND s.commit_sha=f.reviewed_head)
                   AND r.work_ready_at IS NOT NULL AND r.checkpoint_head IS NOT NULL
                   AND ((r.status='awaiting_delivery' AND e.result_payload IS NULL AND r.failure_cause IS NULL)
                     OR (r.status='cancelled' AND r.failure_cause='CANCELLED' AND e.result_processed AND e.result_payload IS NOT NULL))
                   AND NOT EXISTS (SELECT FROM work_delivery_effect d WHERE d.run_id=e.run_id
                       OR (d.work_item_id=e.work_item_id AND d.state NOT IN ('delivered','refused')))
                   AND NOT EXISTS (SELECT FROM work_review_fix other WHERE other.review_id=f.review_id AND other.state='fixing')
                   AND NOT EXISTS (SELECT FROM work_run_effect other WHERE other.work_item_id=e.work_item_id
                       AND other.generation=e.generation AND other.attempt_id<>a.id AND other.created_at>=f.created_at)
                 FOR UPDATE OF f,e,a,original,r,h
                """;

    private boolean held(Connection c, Batch batch) throws SQLException {
        WorkItemEvent item = batch.item();
        WorkControl dispatch = batch.dispatch();
        try (PreparedStatement ps = c.prepareStatement(HELD)) {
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
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && matches(rs, batch, rows.stored(c, batch.fix(), false));
            } catch (IOException | RuntimeException unreadable) {
                return false;
            }
        }
    }

    private boolean matches(ResultSet rs, Batch batch, WorkReviewFixRows.Stored stored) throws SQLException, IOException {
        UUID fix = batch.fix();
        WorkControl dispatch = batch.dispatch();
        List<WorkReviewFixPrompt.Left> left = mapper.readValue(encryption.decrypt(rs.getBytes(1), "work-review-fix-left:" + fix),
                new TypeReference<List<WorkReviewFixPrompt.Left>>() {});
        String run = dispatch.runId();
        if ("cancelled".equals(rs.getString(6))
                && (!(result(rs.getBytes(4), "work-run-result:" + run) instanceof RunResult.RunFailed failed)
                || !run.equals(failed.runId()) || !"CANCELLED".equals(failed.cause()))) return false;
        return result(rs.getBytes(3), "work-run-ready:" + run) instanceof RunResult.RunWorkReady ready
                && run.equals(ready.runId()) && dispatch.build().equals(ready.work()) && ready.head().equals(rs.getString(5))
                && stored.targets().size() == rs.getInt(2) && !left.isEmpty()
                && left.equals(WorkReviewFixPrompt.checksLeft(ready.stepSummary(), stored.targets().size()));
    }

    private RunResult result(byte[] payload, String binding) throws IOException {
        return mapper.readValue(encryption.decrypt(payload, binding), RunResult.class);
    }
}
