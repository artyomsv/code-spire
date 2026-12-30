package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.WorkItemIds;
import dev.codespire.contract.port.EventStore;
import dev.codespire.contract.work.*;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.eventstore.JdbcEventStore;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import jakarta.transaction.Transactional;
import java.sql.*;
import java.util.*;
import javax.sql.DataSource;

/** One JTA transaction enlists every JDBC connection, including the existing encrypted event store. */
@ApplicationScoped
public class WorkItemStore {
    @Inject DataSource dataSource;
    @Inject EventStore events;
    @Inject JdbcEventStore log;
    @Inject WorkSourceRegistry sources;
    @Inject WorkPolicyRegistry policies;
    @Inject WorkItemTransitions transitions;
    @Inject ObjectMapper mapper;
    @Inject EncryptionService encryption;
    @Inject dev.codespire.orchestrator.factory.BuildDefaults buildDefaults;
    @Inject WorkItemProjection projection;
    @Inject WorkItemTitles titles;
    @Inject WorkIdleItems idle;
    @Inject WorkStepAssembly steps;

    WorkStepAssembly.Retry retry(Connection c, WorkItemEvent item) throws SQLException {
        return steps.retry(c, item);
    }

    private static void validateId(String id) {
        if (!validId(id)) throw new IllegalArgumentException("Invalid work item id");
    }

    WorkItemEvent latest(String id) {
        validateId(id);
        return events.latest(id).map(event -> {
            if (event.payload() instanceof WorkItemEvent item) return item;
            throw new IllegalStateException("Non-work event in a work stream");
        }).orElse(null);
    }

    boolean pushObservedAfterStop(WorkItemEvent item) {
        var execution = item.progress().execution();
        if (execution == null || !"stopped".equals(item.workflowStatus())) return false;
        try (Connection c = dataSource.getConnection(); var ps = c.prepareStatement("""
                SELECT 1 FROM work_delivery_effect WHERE work_item_id=? AND generation=? AND run_id=?
                  AND reason='push_observed_after_stop'
                """)) {
            ps.setString(1, item.workItemId());
            ps.setLong(2, item.generation());
            ps.setString(3, execution.runId());
            try (var rs = ps.executeQuery()) { return rs.next(); }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    static boolean validId(String id) {
        return id != null && id.matches("work-v1-[0-9a-f]{64}");
    }
    public List<EventEnvelope> history(String id) {
        validateId(id);
        return workOnly(events.load(id));
    }

    /** The history as {@code c} sees it, for a reader that shows it beside something else of the same moment. */
    List<EventEnvelope> history(Connection c, String id) throws SQLException {
        validateId(id);
        return workOnly(log.load(c, id));
    }

    private static List<EventEnvelope> workOnly(List<EventEnvelope> history) {
        if (history.stream().anyMatch(event -> !(event.payload() instanceof WorkItemEvent)))
            throw new IllegalStateException("Non-work event in a work stream");
        return history;
    }
    /** Retirement belongs to this issue identity across all generations, even after a local Stop. */
    static boolean retired(List<EventEnvelope> history) {
        return history.stream().anyMatch(event -> "WORK_ITEM_RETIRED".equals(((WorkItemEvent) event.payload()).milestone()));
    }

    String retiredId(WorkSourceRegistry.Source source, dev.codespire.worksource.WorkIssueLocation issue) {
        String id = WorkItemIds.of(source.scm(), source.forgeOrigin(), source.repository(), issue.ref());
        return retired(history(id)) ? id : null;
    }

    public WorkItemEvent load(String id) {
        return WorkItemLifecycle.fold(history(id).stream().map(event -> (WorkItemEvent) event.payload()).toList());
    }

    @Transactional
    public String reconcile(WorkSourceRegistry.Source observed, long policyRevision, WorkEvidence evidence, String deliveryId) {
        if (evidence.failure() != null) { sources.health(observed.id(), evidence.failure()); return null; }
        String id = WorkItemIds.of(observed.scm(), observed.forgeOrigin(), observed.repository(), evidence.issue().ref());
        try (Connection c = dataSource.getConnection()) {
            WorkSourceRegistry.Source current = sources.get(c, observed.id(), true).orElse(null);
            if (current == null || !current.enabled() || !current.version().equals(observed.version())
                    || !current.accountId().equals(observed.accountId()) || !current.allowedActors().equals(observed.allowedActors())) {
                sources.health(observed.id(), "source_changed_during_read"); return null;
            }
            if (!current.origin().equals(evidence.issue().ref().origin()) || current.type() != evidence.issue().ref().type()
                    || !current.projectId().equals(evidence.issue().ref().projectId()))
                throw new IllegalArgumentException("Work evidence is outside the registered source");
            WorkPolicyRegistry.Policy policy = policies.get(c, current.repositoryId(), true);
            if (policy.revision() != policyRevision) { sources.health(current.id(), "policy_changed_during_read"); return null; }
            WorkItemTransitions.lockItem(c, id);
            boolean labelled = evidence.labels().stream().anyMatch(label -> policy.mappings().containsKey(label.label()));
            // A ticket that no factory label ever reached gets no item (artyomsv/code-spire#638). A label that was
            // refused does: the item is where an operator reads why. An item that is left out keeps its title and labels current.
            if (!labelled && !idle.isKnown(c, id)) { titles.refresh(c, id, evidence.observed()); sources.health(current.id(), "healthy"); return id; }
            if (!firstDelivery(c, id, deliveryId)) return id;
            List<EventEnvelope> history = history(id);
            if (retired(history)) return id;
            WorkItemEvent previous = WorkItemLifecycle.fold(history.stream().map(event -> (WorkItemEvent) event.payload()).toList());
            WorkItemEvent next = transitions.admission(decide(c, new Observation(id, current, policy, evidence), previous), history.size());
            if (!next.equals(previous)) appendDecision(c, history, next, deliveryId);
            if (!labelled) idle.leaveOut(c, id);
            // The title and the labels are no part of the decision: they are kept beside it, also when nothing was decided.
            titles.refresh(c, id, evidence.observed());
            sources.health(current.id(), "healthy");
            return id;
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        catch (java.io.IOException failure) { throw new IllegalStateException("Cannot encode work event", failure); }
    }

    /** One observed ticket, under the source and the policy that are current. */
    private record Observation(String id, WorkSourceRegistry.Source source, WorkPolicyRegistry.Policy policy, WorkEvidence evidence) {}

    /** What the observation makes of the item, before admission. */
    private WorkItemEvent decide(Connection c, Observation seen, WorkItemEvent previous) throws SQLException {
        WorkSourceRegistry.Source source = seen.source();
        WorkPolicy.Selection selection = transitions.select(source, seen.policy(), seen.evidence(), previous);
        WorkItemEvent.Authority authority = WorkItemTransitions.authority(source);
        WorkItemEvent next = WorkItemLifecycle.reconcile(seen.id(), source.id(), source.repositoryId(), seen.evidence().issue(), seen.policy().revision(), authority, selection, previous);
        if (previous == null) next = pinnedToBot(c, source, next);
        // Before admission, so a drafted item is never turned into a spec permission gate (M4 slice 3, A16).
        if (dev.codespire.orchestrator.factory.BuildDefaults.GENERATED.equals(buildDefaults.get(c, source.repositoryId(), false).preparation()))
            next = WorkDraftLifecycle.admitGenerated(previous, next);
        return next;
    }

    private static WorkItemEvent pinnedToBot(Connection c, WorkSourceRegistry.Source source, WorkItemEvent next) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT bot_account_id FROM scm_provider WHERE id=?")) {
            ps.setObject(1, source.accountId());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? next.controlled(new WorkControl(null, null, null, null, null, null, null, null, rs.getString(1))) : next;
            }
        }
    }

    /** False when this delivery was already handled. The caller holds the item's lock. */
    private static boolean firstDelivery(Connection c, String id, String deliveryId) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("INSERT INTO work_item_delivery(work_item_id,delivery_id) VALUES (?,?) ON CONFLICT DO NOTHING")) {
            ps.setString(1, id); ps.setString(2, deliveryId);
            return ps.executeUpdate() == 1;
        }
    }

    void appendDecision(Connection c, List<EventEnvelope> history, WorkItemEvent next, String cause) throws SQLException, java.io.IOException {
        WorkItemEvent previous = history.isEmpty() ? null : (WorkItemEvent) history.getLast().payload();
        if (previous != null && WorkDraftLifecycle.RETRY_PENDING.equals(previous.reason())) {
            WorkDraftRetries.clear(c, previous.workItemId());
            next = WorkDraftLifecycle.cancelWait(next);
        }
        List<EventEnvelope> appended = new ArrayList<>();
        if (WorkItemLifecycle.clampChanged(previous, next))
            appended.add(EventEnvelope.domain(next.workItemId(), history.size(), cause, null, next.withMilestone("POLICY_CLAMPED")));
        appended.add(EventEnvelope.domain(next.workItemId(), history.size() + appended.size(), cause, null, next));
        events.append(next.workItemId(), history.size(), appended);
        for (EventEnvelope envelope : appended) {
            projection.apply(c, envelope);
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO work_item_outbox(effect_id,work_item_id,effect_type,payload) VALUES (?,?,'WORK_EVENT',?)")) {
                ps.setObject(1, envelope.eventId()); ps.setString(2, next.workItemId());
                ps.setBytes(3, encryption.encrypt(mapper.writeValueAsBytes(envelope), "work-effect:" + envelope.eventId())); ps.executeUpdate();
            }
        }
        // A close, a merge, a takeover or a Stop ends the item's review fix batch with it (artyomsv/code-spire#623).
        WorkReviewFixRows.endedBy(c, next);
    }
}
