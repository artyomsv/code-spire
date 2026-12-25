package dev.codespire.orchestrator.work;

import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.*;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

/**
 * Sends one waiting build when {@link FactoryQueue} says so. The committed claim precedes broker dispatch. An uncertain
 * outcome never authorizes an automatic resend.
 */
@ApplicationScoped
public class WorkRunDispatcher {
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkRunAssembly assembly;
    @Inject FactoryRunProjection runs;
    @Inject WorkRunTransport transport;
    @Inject WorkLandFixes landFixes;
    @Inject FactorySlots slots;
<<<<<<< HEAD
    @Inject WorkDeliveryStores stores;
    @Inject WorkPreparationSweep branches;
    @Inject ResumeTargets targets;
=======
    @Inject WorkRetryStores retryStores;
    @Inject StaleManualFixes manualFixes;
>>>>>>> spire-base-c86da9396b1a804f7346a955684046723c0c6d1a

    /** @return whether the build holds a slot now: it was sent, or nobody can say that it was not
     *  @throws NoFreeSlot when the build may go and no slot is free for it */
    public boolean dispatch(FactoryTurn turn) {
        UUID attempt=turn.attemptId();
        String itemId;
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("SELECT work_item_id FROM work_run_effect WHERE attempt_id=?")) {
            ps.setObject(1,attempt);try(ResultSet rs=ps.executeQuery()){if(!rs.next())return false;itemId=rs.getString(1);}
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
<<<<<<< HEAD
        List<WorkItemEvent> facts = WorkItemTransitions.facts(store.history(itemId));
        WorkItemEvent read = facts.getLast();
        // Read forge evidence outside the claim transaction, including a resend after a definite miss.
        Optional<WorkItemEvent> resumed = facts.reversed().stream().filter(event -> "PHASE_STARTED".equals(event.milestone())
                && attempt.equals(event.progress().attemptId())).findFirst().filter(WorkRunDispatcher::retry);
        boolean fix = resumed.isPresent() && WorkStepLifecycle.entryMode(facts).fixesPullRequest();
        var observed = transitions.observe(read);
        ResumeTargets.Targets pull = fix ? targets.read(read, read.preparation().baseBranch(), observed.source()) : null;
        String base = resumed.isPresent() && !fix ? preparedHead(read) : null;
        boolean available = resumed.isEmpty() || stores.checkpointAvailable(resumed.get().control().resumeCheckpointRun());
        Claim check = new Claim(read, observed, base, available, pull);
        WorkRunAssembly.Prepared prepared=QuarkusTransaction.requiringNew().call(()->claim(itemId,turn,check));
=======
        // Before the tracker and the forge are asked: the row stays pending and a later pass tries it again.
        if(retryStores.holdsBack(itemId,attempt) || manualFixes.holdsBack(itemId))return false;
        WorkItemEvent read=store.load(itemId);
        var observed=transitions.observe(read);
        WorkRunAssembly.Prepared prepared=QuarkusTransaction.requiringNew().call(()->claim(itemId,turn,read,observed));
>>>>>>> spire-base-c86da9396b1a804f7346a955684046723c0c6d1a
        if(prepared==null)return false;
        RunLaunch.Outcome outcome;
        try { outcome=transport.dispatch(prepared.command()); }
        catch(RuntimeException unknown) { outcome=new RunLaunch.Uncertain(new IllegalStateException("Item dispatch outcome is unknown",unknown)); }
        String state=switch(outcome){case RunLaunch.Dispatched ignored->"sent";case RunLaunch.DefiniteMiss ignored->"pending";case RunLaunch.Uncertain ignored->"uncertain";};
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("UPDATE work_run_effect SET state=?,reason=? WHERE attempt_id=? AND state='uncertain'")) {
            ps.setString(1,state);ps.setString(2,"uncertain".equals(state)?"dispatch_uncertain":null);ps.setObject(3,attempt);ps.executeUpdate();
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        return !"pending".equals(state);
    }
    private static boolean retry(WorkItemEvent admitted) {
        return admitted.control() != null && Objects.equals(admitted.control().resumeBuildGeneration(), admitted.generation());
    }

    private String preparedHead(WorkItemEvent item) {
        try {
            return branches.head(item, item.preparation().baseBranch());
        } catch (RuntimeException unavailable) {
            return null;
        }
    }

    private record Claim(WorkItemEvent read, WorkItemTransitions.Observation observed, String base, boolean available, ResumeTargets.Targets pull) {}
    private record RetryCheck(WorkItemEvent current, WorkItemEvent admitted, Claim claim) {}

    private String retryRefusal(Connection c, RetryCheck retry) throws SQLException {
        WorkItemEvent item = retry.current();
        WorkItemEvent admitted = retry.admitted();
        Claim check = retry.claim();
        // Admission counted this run. Late spend can still exhaust the other limits.
        String limit = item.progress().limitReached(admitted.policy().limits(), "intake");
        if (limit != null) return limit;
        if (check.pull() != null) {
            if (check.pull().refusal() != null) return check.pull().refusal();
            return admitted.control().observedHead().equals(check.pull().workBranch().head()) ? null : "resume_preview_changed";
        }
        if (!check.available()) return "checkpoint_unconfirmed";
        if (check.base() == null) return "prepared_base_unavailable";
        if (!item.preparation().baseCommit().equals(check.base())) return "prepared_base_changed";
        WorkStepAssembly.Retry start = store.retry(c, item);
        if (start.refusal() != null) return start.refusal();
        if (!Objects.equals(start.checkpointRun(), admitted.control().resumeCheckpointRun())
                || !Objects.equals(start.head(), admitted.control().observedHead())) return "resume_preview_changed";
        return null;
    }

    private WorkRunAssembly.Prepared claim(String id, FactoryTurn turn, Claim check) {
        WorkItemTransitions.Observation observed = check.observed();
        WorkItemEvent read = check.read();
        UUID attempt=turn.attemptId();
        try(Connection c=dataSource.getConnection()) {
            if(!transitions.current(c,observed))return null;
            WorkItemTransitions.lockItem(c,id);
            var history=store.history(id);WorkItemEvent item=(WorkItemEvent)history.getLast().payload();
            try(PreparedStatement ps=c.prepareStatement("SELECT state,generation FROM work_run_effect WHERE attempt_id=? FOR UPDATE")) {
                ps.setObject(1,attempt);try(ResultSet rs=ps.executeQuery()) {
                    if(!rs.next() || !"pending".equals(rs.getString(1)))return null;
                    if(rs.getLong(2)!=item.generation() || !attempt.equals(item.progress().attemptId()) || !"active".equals(item.workflowStatus()) || !"build".equals(item.phase())) {
                        refuse(c,attempt,"work_item_changed");return null;
                    }
                }
            }
            if(!Objects.equals(read.preparation(),item.preparation()))return null;
            // A step's prompt carries every earlier step's summary: it waits, still pending, until those are stored (PR 287, M-1).
            if(WorkStepSummaries.unacknowledgedStep(c,item))return null;
            // Before any refusal and before a slot is asked for: such a batch has nothing to build, and holds no slot.
            StaleManualFixes.LastLook look=manualFixes.lastLook(c,history);
            if(look==StaleManualFixes.LastLook.HANDED_OVER)refuse(c,attempt,StaleManualFixes.PUSHED);
            if(look!=StaleManualFixes.LastLook.MAY_GO)return null;
            // Intake may have observed a newer policy while this effect was pending. Compare against
            // the decision which admitted this attempt, not that newer observational projection.
            WorkItemEvent admitted=history.stream().map(event->(WorkItemEvent)event.payload())
                    .filter(event->"PHASE_STARTED".equals(event.milestone()) && attempt.equals(event.progress().attemptId()))
                    .findFirst().orElseThrow(()->new IllegalStateException("Build attempt has no admission decision"));
            String refusal=observed.evidence().failure()!=null?observed.evidence().failure():observed.artifacts().failure();
            if(refusal==null && (!transitions.select(observed,item).equals(admitted.policy()) || observed.policy().revision()!=admitted.policyRevision()))refusal="policy_changed_before_dispatch";
            if (refusal == null && retry(admitted)) refusal = retryRefusal(c, new RetryCheck(item, admitted, check));
            if(refusal==null && !transport.available())refusal="publication_hold_unavailable";
            if(refusal!=null) { stop(c,history,item,attempt,refusal);return null; }
            WorkRunAssembly.Prepared prepared;
            WorkLandFixes.Fix fix;
            try {
                fix = landFixes.current(c, history).orElse(null);
            } catch (IllegalStateException | IllegalArgumentException invalid) {
                if (check.pull() == null) throw invalid;
                stop(c, history, item, attempt, "fix_context_missing");
                return null;
            }
            if (check.pull() != null && (fix == null || !fix.pullRequest().equals(check.pull().pullRequest())
                    || !fix.branch().equals(check.pull().workBranch().name())
                    || fix.baseTip() != null && !fix.baseTip().equals(check.pull().preparedBase().head()))) {
                stop(c, history, item, attempt, "resume_preview_changed");
                return null;
            }
            // Refuse invalid work even when no slot is free. Select funding only when the run can go out.
            slots.requireFree(c,turn);
            try { prepared=assembly.assemble(c,observed.source(),item,observed.artifacts(),fix); }
            catch(IllegalStateException | jakarta.ws.rs.BadRequestException unavailable) {
                // The assembly names the rule that refused. Collapsing every cause into one word left an
                // approved plan stopping with nothing to act on, so a known reason is kept as it came.
                stop(c,history,item,attempt,WorkRunAssemblyRefusals.reasonOf(unavailable));return null;
            }
            if (retry(admitted)) {
                dev.codespire.contract.command.RunCommand.ExecuteWorkRun command = prepared.command();
                dev.codespire.contract.command.RunCommand.ExecuteRun execution = command.execution();
                if (!Objects.equals(execution.startFromRunId(), admitted.control().resumeCheckpointRun())
                        || !Objects.equals(execution.startFromRunId() == null ? execution.baseCommit() : execution.startFromHead(),
                                admitted.control().observedHead())) {
                    stop(c, history, item, attempt, "resume_preview_changed");
                    return null;
                }
                if (execution.startFromRunId() != null)
                    prepared = new WorkRunAssembly.Prepared(command.requiringCheckpoint(), prepared.row(), prepared.store());
            }
            if(!runs.queued(prepared.row(),"Prepared work item "+item.issue().issueKey(),item.repositoryId())) {
                refuse(c,attempt,"run_already_recorded");return null;
            }
            try(PreparedStatement ps=c.prepareStatement("UPDATE factory_run SET work_item_id=?,work_phase_attempt_id=?,asked_store_id=?,held_why=? WHERE run_id=? AND (work_item_id IS NULL OR (work_item_id=? AND work_phase_attempt_id=?))")) {
                ps.setString(1,id);ps.setObject(2,attempt);
                ps.setObject(3,prepared.store()==null?null:prepared.store().id(),Types.OTHER);ps.setString(4,prepared.store()==null?null:prepared.store().why());
                ps.setString(5,prepared.command().runId());ps.setString(6,id);ps.setObject(7,attempt);
                if(ps.executeUpdate()!=1)throw new IllegalStateException("Run association already exists");
            }
            // A plan step's required start (M4 slice 3, A2): its ready must name it, and its loss is recorded against it.
            String requiredRun=prepared.command().checkpointRequired()?prepared.command().execution().startFromRunId():null;
            try(PreparedStatement ps=c.prepareStatement("UPDATE work_run_effect SET state='uncertain',reason='dispatch_claimed',run_id=?,preparation_binding=?,required_start_run_id=?,required_start_head=? WHERE attempt_id=?")) {
                ps.setString(1,prepared.command().runId());ps.setString(2,prepared.command().work().preparationBinding());
                ps.setString(3,requiredRun);ps.setString(4,requiredRun==null?null:prepared.command().execution().startFromHead());ps.setObject(5,attempt);ps.executeUpdate();
            }
            String factoryActor=null,reviewerActor=null;
            try(var ps=c.prepareStatement("SELECT a.role,p.bot_account_id FROM repository_account a JOIN scm_provider p ON p.id=a.account_id WHERE a.repository_id=? AND a.role IN ('FACTORY','REVIEWER') FOR SHARE OF p")) {
                ps.setObject(1,item.repositoryId());try(var rs=ps.executeQuery()) {
                    while(rs.next())if("FACTORY".equals(rs.getString(1)))factoryActor=rs.getString(2);else reviewerActor=rs.getString(2);
                }
            }
            WorkControl control=new WorkControl(prepared.command().runId(),prepared.command().work(),prepared.command().execution().branch(),factoryActor,reviewerActor,null,null,null,
                    item.control()==null?null:item.control().trackerActor());
            store.appendDecision(c,history,item.controlled(control).withMilestone("BUILD_DISPATCH_CLAIMED"),"build-claim:"+attempt);
            return prepared;
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        catch(java.io.IOException failure){throw new IllegalStateException("Cannot persist build dispatch",failure);}
    }
    private void stop(Connection c,List<dev.codespire.contract.event.EventEnvelope> history,WorkItemEvent item,UUID attempt,String reason) throws SQLException,java.io.IOException {
        refuse(c,attempt,reason);
        // A land fix's build is handed at land instead, since its pull request stays open (review of slice 7b).
        transitions.decide(c,new WorkItemTransitions.Decision(history,WorkItemLifecycle.state(item,"stopped",reason,"WORK_ITEM_REFUSED",item.gate(),item.progress().reserve(false)),"build-refused:"+attempt));
    }
    private void refuse(Connection c,UUID attempt,String reason) throws SQLException {
        try(PreparedStatement ps=c.prepareStatement("UPDATE work_run_effect SET state='refused',reason=? WHERE attempt_id=? AND state='pending'")) {
            ps.setString(1,reason);ps.setObject(2,attempt);ps.executeUpdate();
        }
    }
}
