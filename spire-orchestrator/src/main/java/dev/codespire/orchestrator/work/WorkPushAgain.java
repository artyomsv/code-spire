package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.work.*;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import javax.sql.DataSource;

/** A parked delivery belongs to a single review request, even after several refusals. */
@ApplicationScoped
public class WorkPushAgain {
    @Inject DataSource dataSource;
    @Inject WorkItemTransitions transitions;
    @Inject WorkDelivery delivery;
    @Inject WorkSourceRegistry sources;
    @Inject WorkClock clock;

    public record Opportunity(long generation, UUID fixId, UUID parkedAttemptId, long revision) {}
    private record Candidate(Opportunity offer, WorkExecution checkpoint) {}

    /** Keep the live read local. Tracker evidence and current path policy are measured on the command. */
    Opportunity offer(List<WorkItemEvent> facts) {
        var item = facts.getLast();
        if (!waiting(item)) return null;
        var source = sources.get(item.sourceId()).orElse(null);
        if (source == null || !source.enabled() || !item.authority().sameDecisionAuthority(WorkItemTransitions.authority(source))
                || !WorkReview.reviewAuto(item) || !item.progress().within(item.policy().limits(), "deliver")
                || !delivery.available(item, "deliver")) return null;
        try (var c = dataSource.getConnection()) {
            var candidate = preview(c, facts, source);
            return candidate == null ? null : candidate.offer();
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    private static boolean waiting(WorkItemEvent item) {
        return "review_fix_forge_refused".equals(item.reason()) && WorkReviewFixLifecycle.handedOver(item)
                && item.gate() == null && item.control() != null && item.preparation() != null;
    }

    private record Selection(WorkItemEvent item, WorkItemEvent request, String review, Candidate candidate) {}

    private Candidate preview(Connection c, List<WorkItemEvent> facts, WorkSourceRegistry.Source source) throws SQLException {
        var selection = selection(facts, source);
        return selection == null ? null : candidate(c, selection, QUERY);
    }

    private Candidate locked(Connection c, List<WorkItemEvent> facts, WorkSourceRegistry.Source source) throws SQLException {
        var selection = selection(facts, source);
        if (selection == null) return null;
        WorkReviewFixRows.lock(c, selection.review());
        if (WorkReviewFixRows.manualFixHolds(c, selection.review())) return null;
        StaleManualFixes.withdraw(c, selection.review());
        return candidate(c, selection, QUERY + " FOR UPDATE OF d,f FOR SHARE OF r,s");
    }

    private Selection selection(List<WorkItemEvent> facts, WorkSourceRegistry.Source source) {
        var item = facts.getLast();
        var request = WorkReviewFixLifecycle.request(facts);
        var handoff = WorkReviewRecheckHistory.handoffFacts(facts).getLast();
        if (!WorkReviewFixLifecycle.REVIEW_FIX_HANDED.equals(handoff.milestone())
                || !waiting(item) || request == null || !source.repositoryId().equals(item.repositoryId())
                || !request.progress().execution().equals(item.progress().execution())) return null;
        var reviewed = item.progress().execution();
        var offer = new Opportunity(item.generation(), request.progress().attemptId(), item.progress().attemptId(), facts.size());
        var checkpoint = facts.reversed().stream().takeWhile(event -> event != request)
                .filter(event -> "PHASE_STARTED".equals(event.milestone()) && "deliver".equals(event.phase())
                        && offer.parkedAttemptId().equals(event.progress().attemptId()))
                .map(event -> event.progress().execution()).findFirst().orElse(null);
        if (checkpoint == null || !checkpoint.deliverable() || !reviewed.pullRequest().equals(checkpoint.pullRequest())
                || !checkpoint.build().preparationBinding().equals(item.preparation().binding())) return null;
        String review = ReviewIds.reviewId(source.repository(), reviewed.pullRequest().number());
        return new Selection(item, request, review, new Candidate(offer, checkpoint));
    }

    private static final String QUERY = """
                SELECT 1 FROM work_delivery_effect d
                JOIN work_review_fix f ON f.fix_id=d.parked_fix_id AND f.work_item_id=d.work_item_id AND f.generation=d.generation
                JOIN factory_run r ON r.run_id=d.run_id AND r.work_item_id=d.work_item_id
                JOIN review_status s ON s.review_id=f.review_id
                WHERE d.attempt_id=? AND d.work_item_id=? AND d.generation=? AND d.run_id=? AND d.state='refused'
                  AND d.parked_available AND d.request IS NULL AND f.fix_id=? AND f.review_id=? AND f.reviewed_head=? AND f.pr_number=?
                  AND NOT f.superseded AND f.fixed_head IS NULL AND r.pushed_ref IS NULL AND f.state='handed' AND f.reason='review_fix_forge_refused' AND f.note='INTERNAL'
                  AND r.status='awaiting_delivery' AND r.ended_at IS NULL AND r.checkpoint_head=? AND r.branch=?
                  AND s.pr_state='OPEN' AND s.repository_id=? AND s.source_branch=r.branch
                  AND NOT EXISTS (SELECT 1 FROM work_run_hold_outbox h WHERE h.run_id=d.run_id)
                  AND NOT EXISTS (SELECT 1 FROM work_delivery_effect other WHERE other.work_item_id=d.work_item_id
                      AND (other.state NOT IN ('delivered','refused')
                          OR other.run_id=d.run_id AND (other.parked_fix_id IS DISTINCT FROM f.fix_id
                              OR other.request IS NOT NULL)))
                  AND NOT EXISTS (SELECT 1 FROM work_review_fix other WHERE other.review_id=f.review_id AND other.state='fixing')
                """;

    private Candidate candidate(Connection c, Selection selection, String sql) throws SQLException {
        var item = selection.item();
        var request = selection.request();
        var review = selection.review();
        var reviewed = item.progress().execution();
        var offer = selection.candidate().offer();
        var checkpoint = selection.candidate().checkpoint();
        if (WorkReviewFixRows.manualFixHoldsNow(c, review)) return null;
        try (var ps = c.prepareStatement(sql)) {
            ps.setObject(1, offer.parkedAttemptId());
            ps.setString(2, item.workItemId());
            ps.setLong(3, item.generation());
            ps.setString(4, checkpoint.runId());
            ps.setObject(5, offer.fixId());
            ps.setString(6, review);
            ps.setString(7, reviewed.head());
            ps.setLong(8, reviewed.pullRequest().number());
            ps.setString(9, checkpoint.head());
            ps.setString(10, request.control().branch());
            ps.setObject(11, item.repositoryId());
            try (var rows = ps.executeQuery()) {
                return rows.next() ? new Candidate(offer, checkpoint) : null;
            }
        }
    }

    WorkItemTransitions.Outcome push(String id, Opportunity expected, String operator) {
        var seen = transitions.require(id);
        if (!waiting(seen)) return stale(seen);
        var observed = transitions.observe(seen);
        return transitions.underLock(id, (c, history, item) -> {
            if (!seen.equals(item) || expected.revision() != history.size() || !transitions.current(c, observed) || observed.evidence().failure() != null
                    || observed.artifacts().failure() != null || !Objects.equals(observed.preparation(), item.preparation())
                    || !item.authority().sameDecisionAuthority(WorkItemTransitions.authority(observed.source()))) return stale(item);
            var facts = WorkItemTransitions.facts(history);
            var candidate = locked(c, facts, observed.source());
            if (candidate == null || !candidate.offer().equals(expected)) return stale(item);
            var spent = delivery.storedCommand(c, expected.parkedAttemptId());
            if (!matches(spent, candidate, facts)) return stale(item);
            var selection = transitions.select(observed, item);
            var resume = item.decision(observed.policy().revision(), WorkItemTransitions.authority(observed.source()),
                    selection, "deliver", "awaiting_input", item.reason(), item.milestone(), null,
                    item.progress().withExecution(candidate.checkpoint()));
            if (!WorkReview.reviewAuto(resume) || !delivery.available(resume, "deliver")) return stale(item);
            var started = WorkItemLifecycle.enter(resume, item, history.size(), false, clock.now(), true,
                    UUID.randomUUID(), WorkItemLifecycle.EntryMode.REVIEW_FIX);
            if (!"PHASE_STARTED".equals(started.milestone())) return stale(item);
            var next = WorkItemLifecycle.state(started, "active", WorkReviewFixLifecycle.PUSH_AGAIN, "PHASE_STARTED",
                    null, started.progress()).controlled(item.control().action(operator, "Push again", item.progress().execution().head()));
            if (!consume(c, expected)) return stale(item);
            transitions.decide(c, new WorkItemTransitions.Decision(history, next, "push-again:" + expected.parkedAttemptId()));
            delivery.issueRetry(c, new WorkDelivery.Retry(next, spent.permit(), observed));
            return new WorkItemTransitions.Outcome(202, next.reason(), next);
        });
    }

    private boolean matches(dev.codespire.contract.command.RunCommand.PublishWorkRun spent, Candidate candidate,
                            List<WorkItemEvent> facts) {
        var checkpoint = candidate.checkpoint();
        var request = WorkReviewFixLifecycle.request(facts);
        String lease = WorkLandFixes.lease(facts, request, request.progress().execution().head());
        return spent != null && spent.permit().reviewFix() && spent.runId().equals(checkpoint.runId())
                && spent.permit().deliveryAttemptId().equals(candidate.offer().parkedAttemptId())
                && spent.permit().head().equals(checkpoint.head()) && spent.permit().work().equals(checkpoint.build())
                && spent.permit().expectedRemoteHead().equals(lease);
    }

    private boolean consume(Connection c, Opportunity expected) throws SQLException {
        try (var ps = c.prepareStatement("UPDATE work_delivery_effect SET parked_available=false WHERE attempt_id=? AND parked_available")) {
            ps.setObject(1, expected.parkedAttemptId());
            if (ps.executeUpdate() != 1) return false;
        }
        try (var ps = c.prepareStatement("UPDATE work_review_fix SET state='fixing',reason=NULL,note=NULL,updated_at=now() WHERE fix_id=? AND state='handed'")) {
            ps.setObject(1, expected.fixId());
            if (ps.executeUpdate() != 1) throw new SQLException("Lost locked repair round");
        }
        return true;
    }

    private static WorkItemTransitions.Outcome stale(WorkItemEvent item) {
        return new WorkItemTransitions.Outcome(409, "publication_unavailable", item);
    }
}
