package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.*;
import dev.codespire.encryption.EncryptionService;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import java.sql.*;
import java.util.*;

/** Project each appended decision in its event-store transaction. */
@ApplicationScoped
class WorkItemProjection {
    @Inject ObjectMapper mapper;
    @Inject EncryptionService encryption;
    @Inject WorkDraftProjection drafts;
    @Inject dev.codespire.orchestrator.readmodel.LandThreads landThreads;
    @Inject WorkStepAssembly steps;

    void apply(Connection c, EventEnvelope envelope) throws SQLException {
        var item = (WorkItemEvent) envelope.payload();
        project(c, item, envelope);
        if (WorkExternalClosure.TICKET_CLOSED.equals(item.milestone())) {
            WorkClosureProjection.apply(c, item);
            projectReservation(c, item);
            return;
        }
        invalidate(c, item);
        projectProgress(c, item);
        projectEffects(c, item, envelope.sequence() + 1);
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
            ps.setBoolean(17, !WorkExternalClosure.TICKET_CLOSED.equals(item.milestone())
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
            try(PreparedStatement ps=c.prepareStatement("INSERT INTO work_verify_effect(attempt_id,work_item_id,generation,run_id,head,needs_slot,needs_images,state) VALUES (?,?,?,?,?,?,?,'pending') ON CONFLICT DO NOTHING")) {
                ps.setObject(1,progress.attemptId());ps.setString(2,item.workItemId());ps.setLong(3,item.generation());
                ps.setString(4,progress.execution().runId());ps.setString(5,progress.execution().head());
                // A check with no commands is answered without a run worker, so it takes no slot.
                ps.setBoolean(6,item.preparation()==null || !item.preparation().verifyCommands().isEmpty());
                ps.setBoolean(7,item.preparation()!=null && !item.preparation().checkImages().isEmpty());ps.executeUpdate();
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
