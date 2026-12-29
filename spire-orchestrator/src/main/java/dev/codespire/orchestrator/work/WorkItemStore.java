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
    @Inject WorkDraftProjection drafts;
    @Inject WorkItemTitles titles;
    @Inject dev.codespire.orchestrator.readmodel.LandThreads landThreads;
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
                generation=excluded.generation,phase=excluded.phase,workflow_status=excluded.workflow_status,reason=excluded.reason,revision=excluded.revision,updated_at=excluded.updated_at,left_out=false,
                policy_clamped=CASE WHEN excluded.policy_clamped THEN true WHEN ? THEN work_item.policy_clamped ELSE false END
                """)) {
            ps.setString(1, item.workItemId()); ps.setObject(2, item.sourceId()); ps.setObject(3, item.repositoryId());
            ps.setString(4, item.issue().ref().issueId()); ps.setString(5, item.issue().issueKey()); ps.setString(6, item.issue().link().toString());
            ps.setLong(7, item.generation());
            ps.setObject(8, item.admittedProfile() == null ? null : item.admittedProfile().id());
            ps.setObject(9, item.admittedProfile() == null ? null : item.admittedProfile().version());
            ps.setLong(10, item.policyRevision()); ps.setString(11, item.phase()); ps.setString(12, item.workflowStatus());
            ps.setString(13, item.reason()); ps.setLong(14, envelope.sequence() + 1); ps.setTimestamp(15, Timestamp.from(envelope.occurredAt()));
            ps.setBoolean(16, "POLICY_CLAMPED".equals(item.milestone()));
            ps.setBoolean(17, !WorkItemLifecycle.TICKET_CLOSED.equals(item.milestone())
                    && "policy_clamped".equals(item.policy().reason()));
            ps.executeUpdate();
        }
    }

    /**
     * The review threads approving a land gate resolves, encrypted (artyomsv/code-spire#655): read once, as the gate opens,
     * so the approval covers what the decision showed. Null when there is no list, and for a gate that is there already,
     * whose own list the upsert leaves alone. A thread an earlier land of this item resolved is left out: the review still
     * holds its finding open, and approving would do nothing to it.
     */
    private byte[] listedThreads(Connection c,WorkItemEvent item,WorkGate gate) throws SQLException {
        WorkExecution execution=item.progress().execution();
        if(!"land".equals(gate.phase()) || !"OPEN".equals(gate.state()) || gate.artifact()==null || execution==null || execution.reviewId()==null)return null;
        try(PreparedStatement ps=c.prepareStatement("SELECT 1 FROM work_item_gate WHERE id=?")) {
            ps.setObject(1,gate.id());try(ResultSet rs=ps.executeQuery()){if(rs.next())return null;}
        }
        List<dev.codespire.orchestrator.readmodel.LandThreads.Listed> listed=landThreads.of(execution.reviewId(),gate.artifact());
        if(listed==null)return null;
        Set<String> resolved=threadsLandResolved(c,item.workItemId());
        try{return encryption.encrypt(mapper.writeValueAsBytes(listed.stream().filter(thread->!resolved.contains(thread.ref())).toList()),WorkLandEffects.threadsBoundTo(item.workItemId()));}
        catch(com.fasterxml.jackson.core.JsonProcessingException failure){throw new IllegalStateException("Cannot record the threads of a land gate",failure);}
    }
    private static Set<String> threadsLandResolved(Connection c,String item) throws SQLException {
        Set<String> refs=new HashSet<>();
        try(PreparedStatement ps=c.prepareStatement("SELECT unnest(threads_resolved) FROM work_land_effect WHERE work_item_id=?")) {
            ps.setString(1,item);try(ResultSet rs=ps.executeQuery()){while(rs.next())refs.add(rs.getString(1));}
        }
        return refs;
    }
    private void projectExecution(Connection c,WorkItemEvent item,long revision) throws SQLException {
        if (WorkItemLifecycle.TICKET_CLOSED.equals(item.milestone())) {
            // Keep attempts and draft projections intact. No withdrawal, run command or tracker write.
            try (PreparedStatement ps = c.prepareStatement("""
                    UPDATE work_item_gate SET state='SUPERSEDED', version=version+1, channel='system', answer_key=?
                    WHERE work_item_id=? AND state='OPEN'
                    """)) {
                ps.setString(1, WorkItemLifecycle.EXTERNAL_CLOSURE);
                ps.setString(2, item.workItemId());
                ps.executeUpdate();
            }
            projectReservation(c, item);
            return;
        }
        invalidate(c, item);
        projectProgress(c, item);
        projectEffects(c, item, revision);
    }

    private void invalidate(Connection c, WorkItemEvent item) throws SQLException {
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
        if ("HUMAN_TAKEOVER".equals(item.milestone()) && WorkStepAssembly.ordinaryBuild(item)) {
            // No delivery permit exists for a parked predecessor. Revoke the interrupted worker as usual.
            WorkRunHoldOutbox.holdExcept(c, item.workItemId(), steps.retry(c, item).checkpointRun());
        } else if ((prEnded || takenOver) && !WorkItemStop.byOperator(item)) WorkRunHoldOutbox.holdRunsAgainOf(c, item.workItemId());
        else WorkRunHoldOutbox.afterDecision(c, item);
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
        // A written draft survives a gate answer. WorkInvitation omits commands once the gate is closed.
        if (!WorkItemStop.rejected(item)) refuseTracker(c, item, "draft");
        // An uncertain merge may already have happened. Leave it to reconciliation.
        try (PreparedStatement ps = c.prepareStatement("UPDATE work_land_effect SET state=CASE WHEN prior_merge_pending THEN 'uncertain' ELSE 'refused' END,"
                + "reason=CASE WHEN prior_merge_pending THEN 'land_merge_unconfirmed' ELSE 'publication_held_by_human' END,next_check_at=NULL,updated_at=now() WHERE work_item_id=? AND (state IN ('pending','checking','waiting_checks') OR (state='uncertain' AND reason='awaiting_send'))")) {
            ps.setString(1, item.workItemId());
            ps.executeUpdate();
        }
    }

    private static void projectReservation(Connection c, WorkItemEvent item) throws SQLException {
        try(PreparedStatement ps=c.prepareStatement("""
                UPDATE work_item SET slot_reserved=?, resumed_fix_review_id=CASE
                  WHEN phase IN ('build','verify','deliver') AND workflow_status IN ('active','waiting_approval','awaiting_input')
                  THEN resumed_fix_review_id END WHERE id=?
                """)) {
            ps.setBoolean(1,item.progress().reserved());ps.setString(2,item.workItemId());ps.executeUpdate();
        }
    }

    private void projectProgress(Connection c, WorkItemEvent item) throws SQLException {
        projectReservation(c, item);
        drafts.project(c,item);
        WorkGate gate=item.gate();
        if(gate!=null)try(PreparedStatement ps=c.prepareStatement("""
                INSERT INTO work_item_gate(id,work_item_id,generation,phase,state,version,item_revision,policy_revision,artifact,
                opened_at,expires_at,resolver,channel,answer_key,note,land_threads) VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
                ON CONFLICT(id) DO UPDATE SET state=excluded.state,version=excluded.version,resolver=excluded.resolver,
                channel=excluded.channel,answer_key=excluded.answer_key,note=excluded.note
                """)) {
            ps.setObject(1,gate.id());ps.setString(2,item.workItemId());ps.setLong(3,gate.generation());ps.setString(4,gate.phase());
            ps.setString(5,gate.state());ps.setLong(6,gate.version());ps.setLong(7,gate.itemRevision());ps.setLong(8,gate.policyRevision());
            ps.setString(9,gate.artifact());ps.setTimestamp(10,Timestamp.from(gate.openedAt()));ps.setTimestamp(11,gate.expiresAt()==null?null:Timestamp.from(gate.expiresAt()));
            ps.setString(12,gate.resolver());ps.setString(13,gate.channel());ps.setString(14,gate.answerKey());
            ps.setBytes(15,gate.note()==null?null:encryption.encrypt(gate.note().getBytes(java.nio.charset.StandardCharsets.UTF_8),"work-gate:"+gate.id()));
            ps.setBytes(16,listedThreads(c,item,gate));ps.executeUpdate();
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
            try(PreparedStatement ps=c.prepareStatement("INSERT INTO work_verify_effect(attempt_id,work_item_id,generation,run_id,head,needs_slot,state) VALUES (?,?,?,?,?,?,'pending') ON CONFLICT DO NOTHING")) {
                ps.setObject(1,progress.attemptId());ps.setString(2,item.workItemId());ps.setLong(3,item.generation());
                ps.setString(4,progress.execution().runId());ps.setString(5,progress.execution().head());
                // A check with no commands is answered without a run worker, so it takes no slot.
                ps.setBoolean(6,item.preparation()==null || !item.preparation().verifyCommands().isEmpty());ps.executeUpdate();
            }
        // Only an approval of this execution's head starts a land: a PHASE_STARTED alone is not one (M4 land, spec §7.3).
        // Only the dashboard shows the thread list, so an approval from the ticket or from a pull request review covers none.
        if("land".equals(item.phase()) && "PHASE_STARTED".equals(item.milestone()) && progress.execution()!=null && progress.execution().pullRequest()!=null
                && gate!=null && "land".equals(gate.phase()) && "APPROVED".equals(gate.state()) && gate.generation()==item.generation()
                && Objects.equals(gate.artifact(),progress.execution().head()))
            try(PreparedStatement ps=c.prepareStatement("INSERT INTO work_land_effect(effect_id,work_item_id,generation,item_revision,pr_number,approved_head,state,land_threads) VALUES (?,?,?,?,?,?,'pending',(SELECT land_threads FROM work_item_gate WHERE id=? AND channel='dashboard')) ON CONFLICT DO NOTHING")) {
                ps.setObject(1,progress.attemptId());ps.setString(2,item.workItemId());ps.setLong(3,item.generation());ps.setLong(4,revision);
                ps.setLong(5,progress.execution().pullRequest().number());ps.setString(6,gate.artifact());ps.setObject(7,gate.id());ps.executeUpdate();
            }
        if("deliver".equals(item.phase()) && "PHASE_STARTED".equals(item.milestone()) && progress.execution()!=null)
            try(PreparedStatement ps=c.prepareStatement("INSERT INTO work_delivery_effect(attempt_id,work_item_id,generation,run_id,state) VALUES (?,?,?,?,'pending') ON CONFLICT DO NOTHING")) {
                ps.setObject(1,progress.attemptId());ps.setString(2,item.workItemId());ps.setLong(3,item.generation());ps.setString(4,progress.execution().runId());ps.executeUpdate();
            }
    }
}
