package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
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
    @Inject WorkDispatch sends;
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkRunAssembly assembly;
    @Inject FactoryRunProjection runs;
    @Inject WorkRunTransport transport;
    @Inject WorkLandFixes landFixes;
    @Inject FactorySlots slots;
    @Inject WorkRetryStores retryStores;
    @Inject WorkStarts starts;
    @Inject StaleManualFixes manualFixes;

<<<<<<< HEAD
    @Scheduled(every="${spire.work-run-interval:5s}",concurrentExecution=Scheduled.ConcurrentExecution.SKIP)
    public void drain() {
        List<UUID> pending=new ArrayList<>();
        sends.recoverResolved(WorkDispatch.Kind.BUILD);
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("SELECT attempt_id FROM work_run_effect WHERE state='pending' ORDER BY created_at LIMIT 20");ResultSet rs=ps.executeQuery()) {
            while(rs.next())pending.add(rs.getObject(1,UUID.class));
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        for(UUID id:pending)dispatch(id);
    }
    public void dispatch(UUID attempt) {
=======
    /** What a claim works from: the item as it was read before, the authority observed then, and the partitions asked for last. */
    private record Claim(String itemId,FactoryTurn turn,WorkItemEvent read,WorkItemTransitions.Observation observed,KnownPartitions known) {}

    /** A claimed build and the partition it goes to, as the claim wrote it down. */
    private record Claimed(RunCommand.ExecuteWorkRun command,RunTarget target) {}

    /** The queued run of a claim, not yet tied to its item. */
    private record Reservation(String itemId,UUID attempt,WorkRunAssembly.Prepared prepared,RunTarget target) {}

    /** @return whether the build holds a slot now: it was sent, or nobody can say that it was not
     *  @throws NoFreeSlot when the build may go and no slot is free for it
     *  @throws NoRoomOnItsHost when the free slots are on hosts that cannot read the build it starts from */
    public boolean dispatch(FactoryTurn turn) {
        UUID attempt=turn.attemptId();
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        String itemId;
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("SELECT work_item_id FROM work_run_effect WHERE attempt_id=?")) {
            ps.setObject(1,attempt);try(ResultSet rs=ps.executeQuery()){if(!rs.next())return false;itemId=rs.getString(1);}
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        // Before the tracker and the forge are asked: the row stays pending and a later pass tries it again.
        if(retryStores.holdsBack(itemId,attempt) || manualFixes.holdsBack(itemId))return false;
        WorkItemEvent read=store.load(itemId);
        if (WorkItemStop.byOperator(read)) return;
        var observed=transitions.observe(read);
<<<<<<< HEAD
        UUID token = UUID.randomUUID();
        WorkRunAssembly.Prepared prepared=QuarkusTransaction.requiringNew().call(()->claim(new BuildClaim(itemId, attempt, read, observed, token)));
        if(prepared==null)return;
        var binding = prepared.command().work();
        var send = new WorkDispatch.Coordinates(WorkDispatch.Kind.BUILD, binding.workItemId(), binding.generation(), attempt, token);
        if (!sends.authorize(send)) return;
=======
        Claim claim=new Claim(itemId,turn,read,observed,turn.topic().get());
        Claimed claimed=QuarkusTransaction.requiringNew().call(()->claim(claim));
        if(claimed==null)return false;
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        RunLaunch.Outcome outcome;
        try { outcome=transport.dispatch(claimed.command(),claimed.target()); }
        catch(RuntimeException unknown) { outcome=new RunLaunch.Uncertain(new IllegalStateException("Item dispatch outcome is unknown",unknown)); }
<<<<<<< HEAD
        if (outcome instanceof RunLaunch.DefiniteMiss) {
            sends.missed(send);
            return;
        }
        String state = outcome instanceof RunLaunch.Dispatched ? "sent" : "uncertain";
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("UPDATE work_run_effect SET state=?,reason=? WHERE attempt_id=? AND state='uncertain'")) {
            ps.setString(1,state);ps.setString(2,"uncertain".equals(state)?"dispatch_uncertain":null);ps.setObject(3,attempt);ps.executeUpdate();
=======
        String state=switch(outcome){case RunLaunch.Dispatched ignored->"sent";case RunLaunch.DefiniteMiss ignored->"pending";case RunLaunch.Uncertain ignored->"uncertain";};
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("UPDATE work_run_effect SET state=?,reason=? WHERE attempt_id=? AND state='uncertain' AND dispatched_at=?")) {
            // Only its own send. A run worker may have given it back meanwhile, and another orchestrator sent it again.
            // The moment is in this row and not in the run's: after a wait for the lock only this row is looked at again.
            ps.setString(1,state);ps.setString(2,"uncertain".equals(state)?"dispatch_uncertain":null);ps.setObject(3,attempt);
            ps.setTimestamp(4,Timestamp.from(claimed.command().dispatchedAt()));ps.executeUpdate();
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        return !"pending".equals(state);
    }
<<<<<<< HEAD
    private record BuildClaim(String id, UUID attempt, WorkItemEvent read, WorkItemTransitions.Observation observed, UUID token) {}

    private WorkRunAssembly.Prepared claim(BuildClaim claim) {
        String id = claim.id();
        UUID attempt = claim.attempt();
        var read = claim.read();
        var observed = claim.observed();
=======
    private Claimed claim(Claim claim) {
        String id=claim.itemId();
        UUID attempt=claim.turn().attemptId();
        WorkItemTransitions.Observation observed=claim.observed();
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        try(Connection c=dataSource.getConnection()) {
            if(!transitions.current(c,observed))return null;
            WorkItemTransitions.lockItem(c,id);
            var history=store.history(id);WorkItemEvent item=(WorkItemEvent)history.getLast().payload();
            if(!claimable(c,attempt,item))return null;
            if(!Objects.equals(claim.read().preparation(),item.preparation()))return null;
            // A step's prompt carries every earlier step's summary: it waits, still pending, until those are stored (PR 287, M-1).
            if(WorkStepSummaries.unacknowledgedStep(c,item))return null;
            // Before any refusal and before a slot is asked for: such a batch has nothing to build, and holds no slot.
            StaleManualFixes.LastLook look=manualFixes.lastLook(c,history);
            if(look==StaleManualFixes.LastLook.HANDED_OVER)refuse(c,attempt,StaleManualFixes.PUSHED);
            if(look!=StaleManualFixes.LastLook.MAY_GO)return null;
            String refusal=refusal(claim,history,item);
            if(refusal!=null) { stop(c,history,item,attempt,refusal);return null; }
<<<<<<< HEAD
            WorkRunAssembly.Prepared prepared;
            // A land fix builds on its own pull request's branch from the approved head (A7); null for every other build.
            WorkLandFixes.Fix fix=landFixes.current(c,history).orElse(null);
            try { prepared=assembly.assemble(c,observed.source(),item,observed.artifacts(),fix); }
            catch(IllegalStateException | jakarta.ws.rs.BadRequestException unavailable) {
                // The assembly names the rule that refused. Collapsing every cause into one word left an
                // approved plan stopping with nothing to act on, so a known reason is kept as it came.
                stop(c,history,item,attempt,WorkRunAssemblyRefusals.reasonOf(unavailable));return null;
            }
            if(!runs.queued(prepared.row(),"Prepared work item "+item.issue().issueKey(),item.repositoryId())) {
                refuse(c,attempt,"run_already_recorded");return null;
            }
            try(PreparedStatement ps=c.prepareStatement("UPDATE factory_run SET work_item_id=?,work_phase_attempt_id=? WHERE run_id=? AND (work_item_id IS NULL OR (work_item_id=? AND work_phase_attempt_id=?))")) {
                ps.setString(1,id);ps.setObject(2,attempt);ps.setString(3,prepared.command().runId());
                ps.setString(4,id);ps.setObject(5,attempt);
                if(ps.executeUpdate()!=1)throw new IllegalStateException("Run association already exists");
            }
            // A plan step's required start (M4 slice 3, A2): its ready must name it, and its loss is recorded against it.
            String requiredRun=prepared.command().checkpointRequired()?prepared.command().execution().startFromRunId():null;
            try(PreparedStatement ps=c.prepareStatement("UPDATE work_run_effect SET state='uncertain',reason='awaiting_send',run_id=?,preparation_binding=?,required_start_run_id=?,required_start_head=?,send_claim=? WHERE attempt_id=?")) {
                ps.setString(1,prepared.command().runId());ps.setString(2,prepared.command().work().preparationBinding());
                ps.setString(3,requiredRun);ps.setString(4,requiredRun==null?null:prepared.command().execution().startFromHead());ps.setObject(5,claim.token());ps.setObject(6,attempt);ps.executeUpdate();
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
=======
            return take(c,claim,history);
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        catch(java.io.IOException failure){throw new IllegalStateException("Cannot persist build dispatch",failure);}
    }
    /** The build may go: takes a slot, assembles the command and writes both down. Null when the assembly refused it. */
    private Claimed take(Connection c,Claim claim,List<dev.codespire.contract.event.EventEnvelope> history) throws SQLException,java.io.IOException {
        UUID attempt=claim.turn().attemptId();
        WorkItemEvent item=(WorkItemEvent)history.getLast().payload();
        WorkRunAssembly.Prepared prepared;
        // A land fix builds on its own pull request's branch from the approved head (A7); null for every other build.
        WorkLandFixes.Fix fix=landFixes.current(c,history).orElse(null);
        // Here and no earlier, so that a build which may not run is refused with no slot free. Here and no later, so
        // that the key and the seat are chosen when the build goes out.
        // The host is asked for again: the row may have come after the pass wrote down where the waiting builds start.
        RunTarget target=slots.requireFree(c,claim.turn().at(starts.placeOf(c,history)),claim.known());
        try { prepared=assembly.assemble(c,claim.observed().source(),item,claim.observed().artifacts(),fix); }
        catch(IllegalStateException | jakarta.ws.rs.BadRequestException unavailable) {
            // The assembly names the rule that refused. Collapsing every cause into one word left an
            // approved plan stopping with nothing to act on, so a known reason is kept as it came.
            stop(c,history,item,attempt,WorkRunAssemblyRefusals.reasonOf(unavailable));return null;
        }
        if(!runs.queued(prepared.row(),"Prepared work item "+item.issue().issueKey(),item.repositoryId())) {
            refuse(c,attempt,"run_already_recorded");return null;
        }
        RunCommand.ExecuteWorkRun command=prepared.command().sentAt(reserve(c,new Reservation(claim.itemId(),attempt,prepared,target)));
        markClaimed(c,attempt,command);
        store.appendDecision(c,history,item.controlled(controlOf(c,item,command)).withMilestone("BUILD_DISPATCH_CLAIMED"),"build-claim:"+attempt);
        return new Claimed(command,target);
    }
    /** The row still waits and the item still runs this attempt; a stale row is refused, never dispatched. */
    private boolean claimable(Connection c,UUID attempt,WorkItemEvent item) throws SQLException {
        try(PreparedStatement ps=c.prepareStatement("SELECT state,generation FROM work_run_effect WHERE attempt_id=? FOR UPDATE")) {
            ps.setObject(1,attempt);try(ResultSet rs=ps.executeQuery()) {
                if(!rs.next() || !"pending".equals(rs.getString(1)))return false;
                if(rs.getLong(2)!=item.generation() || !attempt.equals(item.progress().attemptId()) || !"active".equals(item.workflowStatus()) || !"build".equals(item.phase())) {
                    refuse(c,attempt,"work_item_changed");return false;
                }
            }
        }
        return true;
    }
    /** Why this build may not go out, or null when it may. */
    private String refusal(Claim claim,List<dev.codespire.contract.event.EventEnvelope> history,WorkItemEvent item) {
        UUID attempt=claim.turn().attemptId();
        WorkItemTransitions.Observation observed=claim.observed();
        // Intake may have observed a newer policy while this effect was pending. Compare against
        // the decision which admitted this attempt, not that newer observational projection.
        WorkItemEvent admitted=history.stream().map(event->(WorkItemEvent)event.payload())
                .filter(event->"PHASE_STARTED".equals(event.milestone()) && attempt.equals(event.progress().attemptId()))
                .findFirst().orElseThrow(()->new IllegalStateException("Build attempt has no admission decision"));
        String refusal=observed.evidence().failure()!=null?observed.evidence().failure():observed.artifacts().failure();
        if(refusal==null && (!transitions.select(observed,item).equals(admitted.policy()) || observed.policy().revision()!=admitted.policyRevision()))refusal="policy_changed_before_dispatch";
        if(refusal==null && !transport.available())refusal="publication_hold_unavailable";
        return refusal;
    }
    /**
     * In the claim's transaction: ties the run to its item, and the next claim counts it for the worker that reads this partition.
     * The run starts now, also one that is sent again: how long it waited is no time that the item worked.
     *
     * @return that moment, as the row has it. It tells this send from every other one of the same run ({@link RunSends})
     */
    private static java.time.Instant reserve(Connection c,Reservation reservation) throws SQLException {
        WorkRunAssembly.Prepared prepared=reservation.prepared();
        try(PreparedStatement ps=c.prepareStatement("UPDATE factory_run SET started_at=now(),work_item_id=?,work_phase_attempt_id=?,asked_store_id=?,held_why=?,dispatched_to=?,dispatched_partition=?"
                + " WHERE run_id=? AND (work_item_id IS NULL OR (work_item_id=? AND work_phase_attempt_id=?)) RETURNING started_at")) {
            ps.setString(1,reservation.itemId());ps.setObject(2,reservation.attempt());
            ps.setObject(3,prepared.store()==null?null:prepared.store().id(),Types.OTHER);ps.setString(4,prepared.store()==null?null:prepared.store().why());
            ps.setString(5,reservation.target().workerId());ps.setObject(6,reservation.target().partition(),Types.INTEGER);
            ps.setString(7,prepared.command().runId());ps.setString(8,reservation.itemId());ps.setObject(9,reservation.attempt());
            try(ResultSet rs=ps.executeQuery()) {
                if(!rs.next())throw new IllegalStateException("Run association already exists");
                return rs.getTimestamp(1).toInstant();
            }
        }
    }
    /** Before the dispatch: an outcome lost after this is uncertain, never resent. */
    private static void markClaimed(Connection c,UUID attempt,RunCommand.ExecuteWorkRun command) throws SQLException {
        // A plan step's required start (M4 slice 3, A2): its ready must name it, and its loss is recorded against it.
        String requiredRun=command.checkpointRequired()?command.execution().startFromRunId():null;
        try(PreparedStatement ps=c.prepareStatement("UPDATE work_run_effect SET state='uncertain',reason='dispatch_claimed',run_id=?,preparation_binding=?,required_start_run_id=?,required_start_head=?,dispatched_at=? WHERE attempt_id=?")) {
            ps.setString(1,command.runId());ps.setString(2,command.work().preparationBinding());
            ps.setString(3,requiredRun);ps.setString(4,requiredRun==null?null:command.execution().startFromHead());
            ps.setTimestamp(5,Timestamp.from(command.dispatchedAt()));ps.setObject(6,attempt);ps.executeUpdate();
        }
    }
    private static WorkControl controlOf(Connection c,WorkItemEvent item,RunCommand.ExecuteWorkRun command) throws SQLException {
        String factoryActor=null,reviewerActor=null;
        try(PreparedStatement ps=c.prepareStatement("SELECT a.role,p.bot_account_id FROM repository_account a JOIN scm_provider p ON p.id=a.account_id WHERE a.repository_id=? AND a.role IN ('FACTORY','REVIEWER') FOR SHARE OF p")) {
            ps.setObject(1,item.repositoryId());try(ResultSet rs=ps.executeQuery()) {
                while(rs.next())if("FACTORY".equals(rs.getString(1)))factoryActor=rs.getString(2);else reviewerActor=rs.getString(2);
            }
        }
        return new WorkControl(command.runId(),command.work(),command.execution().branch(),factoryActor,reviewerActor,null,null,null,
                item.control()==null?null:item.control().trackerActor());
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
