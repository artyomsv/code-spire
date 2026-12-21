package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.WorkItemIds;
import dev.codespire.contract.port.EventStore;
import dev.codespire.contract.work.*;
import dev.codespire.encryption.EncryptionService;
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
    @Inject WorkSourceRegistry sources;
    @Inject WorkPolicyRegistry policies;
    @Inject WorkItemTransitions transitions;
    @Inject ObjectMapper mapper;
    @Inject EncryptionService encryption;
    @Inject dev.codespire.orchestrator.factory.BuildDefaults buildDefaults;
    @Inject WorkDraftProjection drafts;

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
        if (!validId(id)) throw new IllegalArgumentException("Invalid work item id");
        List<EventEnvelope> history = events.load(id);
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
            try (PreparedStatement ps = c.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?,0))")) {
                ps.setString(1, id); ps.execute();
            }
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO work_item_delivery(work_item_id,delivery_id) VALUES (?,?) ON CONFLICT DO NOTHING")) {
                ps.setString(1, id); ps.setString(2, deliveryId);
                if (ps.executeUpdate() == 0) return id;
            }
            List<EventEnvelope> history = history(id);
            if (retired(history)) return id;
            WorkItemEvent previous = WorkItemLifecycle.fold(history.stream().map(event -> (WorkItemEvent) event.payload()).toList());
            WorkPolicy.Selection selection = transitions.select(current, policy, evidence, previous);
            WorkItemEvent.Authority authority = WorkItemTransitions.authority(current);
            WorkItemEvent next = WorkItemLifecycle.reconcile(id, current.id(), current.repositoryId(), evidence.issue(), policy.revision(), authority, selection, previous);
            if(previous==null)try(var ps=c.prepareStatement("SELECT bot_account_id FROM scm_provider WHERE id=?")) {
                ps.setObject(1,current.accountId());try(var rs=ps.executeQuery()) {
                    if(rs.next())next=next.controlled(new WorkControl(null,null,null,null,null,null,null,null,rs.getString(1)));
                }
            }
            // Before admission, so a drafted item is never turned into a spec permission gate (M4 slice 3, A16).
            if (dev.codespire.orchestrator.factory.BuildDefaults.GENERATED.equals(buildDefaults.get(c, current.repositoryId(), false).preparation()))
                next = WorkDraftLifecycle.admitGenerated(previous, next);
            next = transitions.admission(next, history.size());
            if (next.equals(previous)) { sources.health(current.id(), "healthy"); return id; }
            appendDecision(c, history, next, deliveryId);
            sources.health(current.id(), "healthy");
            return id;
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        catch (java.io.IOException failure) { throw new IllegalStateException("Cannot encode work event", failure); }
    }

    void appendDecision(Connection c, List<EventEnvelope> history, WorkItemEvent next, String cause) throws SQLException, java.io.IOException {
        WorkItemEvent previous = history.isEmpty() ? null : (WorkItemEvent) history.getLast().payload();
        List<EventEnvelope> appended = new ArrayList<>();
        if (WorkItemLifecycle.clampChanged(previous, next))
            appended.add(EventEnvelope.domain(next.workItemId(), history.size(), cause, null, next.withMilestone("POLICY_CLAMPED")));
        appended.add(EventEnvelope.domain(next.workItemId(), history.size() + appended.size(), cause, null, next));
        events.append(next.workItemId(), history.size(), appended);
        for (EventEnvelope envelope : appended) {
            project(c, (WorkItemEvent) envelope.payload(), envelope);
            projectExecution(c, (WorkItemEvent) envelope.payload(), envelope.sequence() + 1);
            try (PreparedStatement ps = c.prepareStatement("INSERT INTO work_item_outbox(effect_id,work_item_id,effect_type,payload) VALUES (?,?,'WORK_EVENT',?)")) {
                ps.setObject(1, envelope.eventId()); ps.setString(2, next.workItemId());
                ps.setBytes(3, encryption.encrypt(mapper.writeValueAsBytes(envelope), "work-effect:" + envelope.eventId())); ps.executeUpdate();
            }
        }
        // A close, a merge, a takeover or a Stop ends the item's review fix batch with it (artyomsv/code-spire#623).
        WorkReviewFixRows.endedBy(c, next);
    }

    private void project(Connection c, WorkItemEvent item, EventEnvelope envelope) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                INSERT INTO work_item(id,source_id,repository_id,issue_id,issue_key,tracker_url,generation,profile_id,profile_version,
                policy_revision,phase,workflow_status,reason,revision,updated_at,policy_clamped) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT (id) DO UPDATE SET issue_key=excluded.issue_key,tracker_url=excluded.tracker_url,
                profile_id=excluded.profile_id,profile_version=excluded.profile_version,policy_revision=excluded.policy_revision,
                generation=excluded.generation,phase=excluded.phase,workflow_status=excluded.workflow_status,reason=excluded.reason,revision=excluded.revision,updated_at=excluded.updated_at,
                policy_clamped=CASE WHEN excluded.policy_clamped THEN true WHEN ? THEN work_item.policy_clamped ELSE false END
                """)) {
            ps.setString(1, item.workItemId()); ps.setObject(2, item.sourceId()); ps.setObject(3, item.repositoryId());
            ps.setString(4, item.issue().ref().issueId()); ps.setString(5, item.issue().issueKey()); ps.setString(6, item.issue().link().toString());
            ps.setLong(7, item.generation());
            ps.setObject(8, item.admittedProfile() == null ? null : item.admittedProfile().id());
            ps.setObject(9, item.admittedProfile() == null ? null : item.admittedProfile().version());
            ps.setLong(10, item.policyRevision()); ps.setString(11, item.phase()); ps.setString(12, item.workflowStatus());
            ps.setString(13, item.reason()); ps.setLong(14, envelope.sequence() + 1); ps.setTimestamp(15, Timestamp.from(envelope.occurredAt()));
            ps.setBoolean(16, "POLICY_CLAMPED".equals(item.milestone())); ps.setBoolean(17, "policy_clamped".equals(item.policy().reason()));
            ps.executeUpdate();
        }
    }

    private void projectExecution(Connection c,WorkItemEvent item,long revision) throws SQLException {
        invalidate(c, item);
        projectProgress(c, item);
        projectEffects(c, item, revision);
    }

    private static void invalidate(Connection c, WorkItemEvent item) throws SQLException {
        boolean prEnded = Set.of("WORK_ITEM_LANDED", "PULL_REQUEST_CLOSED").contains(item.milestone());
        boolean takenOver = Set.of("HUMAN_TAKEOVER", "WORK_ITEM_RETIRED").contains(item.milestone());
        boolean withdrawn = takenOver || WorkItemStop.rejected(item) || WorkItemStop.COMMANDS.contains(item.milestone());
        if (prEnded || withdrawn || Set.of("WORK_ITEM_REFUSED","GATE_SUPERSEDED","READMITTED","PHASE_FAILED","ARTIFACTS_REQUIRED").contains(item.milestone())) {
            // A post-land row tells the ticket about a merge that happened; no later decision undoes the merge (A1).
            // A ticket write for a phase that happened is still true after a merge or a close, so only the other facts refuse it.
            if (!prEnded) refuseTracker(c, item, "phase");
            refusePending(c, item);
        }
        if (prEnded || withdrawn) {
            try (PreparedStatement ps = c.prepareStatement("UPDATE work_delivery_effect SET state='refused',reason='publication_held_by_human' WHERE work_item_id=? AND (state IN ('pending','pushed') OR reason='awaiting_send' OR (state='publishing' AND ?))")) {
                ps.setString(1, item.workItemId());
                ps.setBoolean(2, !WorkItemStop.byOperator(item));
                ps.executeUpdate();
            }
        }
        if (withdrawn) withdraw(c, item);
        if ((prEnded || takenOver) && !WorkItemStop.byOperator(item)) WorkRunHoldOutbox.holdRunsAgainOf(c, item.workItemId());
        else if (WorkRunHoldOutbox.dropsItsBuilds(item)) WorkRunHoldOutbox.holdRunsOf(c, item.workItemId());
    }

    private static void refusePending(Connection c, WorkItemEvent item) throws SQLException {
        // A claimed run that lost permission has no worker to send its terminal report.
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE factory_run SET status='cancelled',ended_at=now()
                WHERE work_item_id=? AND status='queued' AND run_id IN (
                    SELECT run_id FROM work_run_effect WHERE work_item_id=? AND state='uncertain' AND reason='awaiting_send'
                    UNION ALL
                    SELECT run_id FROM work_prepare_effect WHERE work_item_id=? AND state='uncertain' AND reason='awaiting_send')
                """)) {
            for (int index = 1; index <= 3; index++) ps.setString(index, item.workItemId());
            ps.executeUpdate();
        }
        try(PreparedStatement ps=c.prepareStatement("UPDATE work_run_effect SET state='refused',reason='work_item_invalidated' WHERE work_item_id=? AND (state='pending' OR (state='uncertain' AND reason='awaiting_send'))")) {
            ps.setString(1,item.workItemId());ps.executeUpdate();
        }
        try(PreparedStatement ps=c.prepareStatement("UPDATE work_verify_effect SET state='refused',reason='work_item_invalidated' WHERE work_item_id=? AND (state='pending' OR (state='uncertain' AND reason='awaiting_send'))")) {
            ps.setString(1,item.workItemId());ps.executeUpdate();
        }
        try(PreparedStatement ps=c.prepareStatement("UPDATE work_prepare_effect SET state='refused',reason='work_item_invalidated',updated_at=now() WHERE work_item_id=? AND (state='pending' OR (state='uncertain' AND reason='awaiting_send'))")) {
            ps.setString(1,item.workItemId());ps.executeUpdate();
        }
    }

    private static void refuseTracker(Connection c, WorkItemEvent item, String effectClass) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                UPDATE work_tracker_outbox SET state='refused',reason='work_item_invalidated'
                WHERE work_item_id=? AND state='pending' AND effect_class=?
                """)) {
            ps.setString(1, item.workItemId());
            ps.setString(2, effectClass);
            ps.executeUpdate();
        }
    }

    private static void withdraw(Connection c, WorkItemEvent item) throws SQLException {
        refuseTracker(c, item, "draft");
        // An uncertain merge may already have happened. Leave it to reconciliation.
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_land_effect SET state=CASE WHEN prior_merge_pending THEN 'uncertain' ELSE 'refused' END,"
                + "reason=CASE WHEN prior_merge_pending THEN 'land_merge_unconfirmed' ELSE 'publication_held_by_human' END,next_check_at=NULL,updated_at=now() WHERE work_item_id=? AND (state IN ('pending','checking','waiting_checks') OR (state='uncertain' AND reason='awaiting_send'))")) {
            ps.setString(1, item.workItemId());
            ps.executeUpdate();
        }
    }

    private void projectProgress(Connection c, WorkItemEvent item) throws SQLException {
        try(PreparedStatement ps=c.prepareStatement("UPDATE work_item SET slot_reserved=? WHERE id=?")) {
            ps.setBoolean(1,item.progress().reserved());ps.setString(2,item.workItemId());ps.executeUpdate();
        }
        drafts.project(c,item);
        WorkGate gate=item.gate();
        if(gate!=null)try(PreparedStatement ps=c.prepareStatement("""
                INSERT INTO work_item_gate(id,work_item_id,generation,phase,state,version,item_revision,policy_revision,artifact,
                opened_at,expires_at,resolver,channel,answer_key,note) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT(id) DO UPDATE SET state=excluded.state,version=excluded.version,resolver=excluded.resolver,
                channel=excluded.channel,answer_key=excluded.answer_key,note=excluded.note
                """)) {
            ps.setObject(1,gate.id());ps.setString(2,item.workItemId());ps.setLong(3,gate.generation());ps.setString(4,gate.phase());
            ps.setString(5,gate.state());ps.setLong(6,gate.version());ps.setLong(7,gate.itemRevision());ps.setLong(8,gate.policyRevision());
            ps.setString(9,gate.artifact());ps.setTimestamp(10,Timestamp.from(gate.openedAt()));ps.setTimestamp(11,gate.expiresAt()==null?null:Timestamp.from(gate.expiresAt()));
            ps.setString(12,gate.resolver());ps.setString(13,gate.channel());ps.setString(14,gate.answerKey());
            ps.setBytes(15,gate.note()==null?null:encryption.encrypt(gate.note().getBytes(java.nio.charset.StandardCharsets.UTF_8),"work-gate:"+gate.id()));ps.executeUpdate();
        }
        WorkProgress progress=item.progress();
        if(progress.attemptId()!=null)try(PreparedStatement ps=c.prepareStatement("""
                INSERT INTO work_phase_attempt(id,work_item_id,generation,phase,state,started_at) VALUES (?,?,?,?,?,?)
                ON CONFLICT(id) DO UPDATE SET state=excluded.state
                """)) {
            ps.setObject(1,progress.attemptId());ps.setString(2,item.workItemId());ps.setLong(3,item.generation());
            ps.setString(4,progress.attemptPhase());ps.setString(5,progress.attemptState());ps.setTimestamp(6,Timestamp.from(progress.startedAt()));ps.executeUpdate();
        }
    }

    private static void projectEffects(Connection c, WorkItemEvent item, long revision) throws SQLException {
        WorkProgress progress = item.progress();
        WorkGate gate = item.gate();
        if(item.preparation()!=null && "build".equals(item.phase()) && "PHASE_STARTED".equals(item.milestone()))
            try(PreparedStatement ps=c.prepareStatement("INSERT INTO work_run_effect(attempt_id,work_item_id,generation,state) VALUES (?,?,?,'pending') ON CONFLICT DO NOTHING")) {
                ps.setObject(1,progress.attemptId());ps.setString(2,item.workItemId());ps.setLong(3,item.generation());ps.executeUpdate();
            }
        if("verify".equals(item.phase()) && "PHASE_STARTED".equals(item.milestone()) && progress.execution()!=null)
            try(PreparedStatement ps=c.prepareStatement("INSERT INTO work_verify_effect(attempt_id,work_item_id,generation,run_id,head,state) VALUES (?,?,?,?,?,'pending') ON CONFLICT DO NOTHING")) {
                ps.setObject(1,progress.attemptId());ps.setString(2,item.workItemId());ps.setLong(3,item.generation());
                ps.setString(4,progress.execution().runId());ps.setString(5,progress.execution().head());ps.executeUpdate();
            }
        // Only an approval of this execution's head starts a land: a PHASE_STARTED alone is not one (M4 land, spec §7.3).
        if("land".equals(item.phase()) && "PHASE_STARTED".equals(item.milestone()) && progress.execution()!=null && progress.execution().pullRequest()!=null
                && gate!=null && "land".equals(gate.phase()) && "APPROVED".equals(gate.state()) && gate.generation()==item.generation()
                && Objects.equals(gate.artifact(),progress.execution().head()))
            try(PreparedStatement ps=c.prepareStatement("INSERT INTO work_land_effect(effect_id,work_item_id,generation,item_revision,pr_number,approved_head,state) VALUES (?,?,?,?,?,?,'pending') ON CONFLICT DO NOTHING")) {
                ps.setObject(1,progress.attemptId());ps.setString(2,item.workItemId());ps.setLong(3,item.generation());ps.setLong(4,revision);
                ps.setLong(5,progress.execution().pullRequest().number());ps.setString(6,gate.artifact());ps.executeUpdate();
            }
        if("deliver".equals(item.phase()) && "PHASE_STARTED".equals(item.milestone()) && progress.execution()!=null)
            try(PreparedStatement ps=c.prepareStatement("INSERT INTO work_delivery_effect(attempt_id,work_item_id,generation,run_id,state) VALUES (?,?,?,?,'pending') ON CONFLICT DO NOTHING")) {
                ps.setObject(1,progress.attemptId());ps.setString(2,item.workItemId());ps.setLong(3,item.generation());ps.setString(4,progress.execution().runId());ps.executeUpdate();
            }
    }
}
