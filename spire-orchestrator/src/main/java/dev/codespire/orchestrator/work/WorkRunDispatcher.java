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
    @Inject WorkDispatch sends;
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkRunAssembly assembly;
    @Inject FactoryRunProjection runs;
    @Inject WorkRunTransport transport;
    @Inject WorkLandFixes landFixes;
    @Inject FactorySlots slots;
    @Inject WorkDeliveryStores stores;
    @Inject WorkPreparationSweep branches;
    @Inject ResumeTargets targets;
    @Inject WorkRetryStores retryStores;
    @Inject WorkStarts starts;
    @Inject StaleManualFixes manualFixes;
    @Inject WorkUnreadTicket unread;

    /** What a claim works from: the item as it was read before, the authority observed then, and the partitions asked for last. */
    private record Claim(String itemId,FactoryTurn turn,WorkItemEvent read,WorkItemTransitions.Observation observed,KnownPartitions known,Evidence evidence) {}

    /** A claimed build and the partition it goes to, as the claim wrote it down. */
    private record Claimed(RunCommand.ExecuteWorkRun command,RunTarget target, UUID token) {}

    /** The queued run of a claim, not yet tied to its item. */
    private record Reservation(String itemId,UUID attempt,WorkRunAssembly.Prepared prepared,RunTarget target) {}

    /** @return whether the build holds a slot now: it was sent, or nobody can say that it was not
     *  @throws NoFreeSlot when the build may go and no slot is free for it
     *  @throws NoRoomOnItsHost when the free slots are on hosts that cannot read the build it starts from */
    public boolean dispatch(FactoryTurn turn) {
        UUID attempt=turn.attemptId();
        String itemId;
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("SELECT work_item_id FROM work_run_effect WHERE attempt_id=?")) {
            ps.setObject(1,attempt);try(ResultSet rs=ps.executeQuery()){if(!rs.next())return false;itemId=rs.getString(1);}
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        // Before the tracker and the forge are asked: the row stays pending and a later pass tries it again.
        if(unread.isPaused(attempt) || retryStores.holdsBack(itemId,attempt) || manualFixes.holdsBack(itemId))return false;
        List<WorkItemEvent> facts = WorkItemTransitions.facts(store.history(itemId));
        WorkItemEvent read = facts.getLast();
        // Read forge evidence outside the claim transaction, including a resend after a definite miss.
        Optional<WorkItemEvent> resumed = facts.reversed().stream().filter(event -> "PHASE_STARTED".equals(event.milestone())
                && attempt.equals(event.progress().attemptId())).findFirst().filter(WorkRunDispatcher::retry);
        boolean fix = resumed.isPresent() && WorkStepLifecycle.entryMode(facts).fixesPullRequest();
        var observed = transitions.observe(read);
        if (isCurrent(read, attempt) && unread.mustWait(attempt, observed)) return false;
        ResumeTargets.Targets pull = fix ? targets.read(read, read.preparation().baseBranch(), observed.source()) : null;
        String base = resumed.isPresent() && !fix ? preparedHead(read) : null;
        boolean available = resumed.map(event -> stores.checkpointAvailable(event.control().resumeCheckpointRun())).orElse(true);
        Claim claim=new Claim(itemId,turn,read,observed,turn.topic().get(),new Evidence(base, available, pull));
        Claimed claimed=QuarkusTransaction.requiringNew().call(()->claim(claim));
        if(claimed==null)return false;
        var binding = claimed.command().work();
        var send = new WorkDispatch.Coordinates(WorkDispatch.Kind.BUILD, binding.workItemId(), binding.generation(), attempt, claimed.token());
        if (!sends.authorize(send)) return false;
        RunLaunch.Outcome outcome;
        try { outcome=transport.dispatch(claimed.command(),claimed.target()); }
        catch(RuntimeException unknown) { outcome=new RunLaunch.Uncertain(new IllegalStateException("Item dispatch outcome is unknown",unknown)); }
        if (outcome instanceof RunLaunch.DefiniteMiss) {
            sends.missed(send);
            return false;
        }
        String state = outcome instanceof RunLaunch.Dispatched ? "sent" : "uncertain";
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("UPDATE work_run_effect SET state=?,reason=? WHERE attempt_id=? AND state='uncertain' AND dispatched_at=?")) {
            // Only its own send. A run worker may have given it back meanwhile, and another orchestrator sent it again.
            // The moment is in this row and not in the run's: after a wait for the lock only this row is looked at again.
            ps.setString(1,state);ps.setString(2,"uncertain".equals(state)?"dispatch_uncertain":null);ps.setObject(3,attempt);
            ps.setTimestamp(4,Timestamp.from(claimed.command().dispatchedAt()));ps.executeUpdate();
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        return true;
    }
    /** A build that the item no longer waits for is refused by its claim, whatever the tracker says. */
    private static boolean isCurrent(WorkItemEvent item, UUID attempt) {
        return attempt.equals(item.progress().attemptId()) && "active".equals(item.workflowStatus());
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

    private record Evidence(String base, boolean available, ResumeTargets.Targets pull) {}
    private record RetryCheck(WorkItemEvent current, WorkItemEvent admitted, Evidence claim) {}

    private String retryRefusal(Connection c, RetryCheck retry) throws SQLException {
        WorkItemEvent item = retry.current();
        WorkItemEvent admitted = retry.admitted();
        Evidence check = retry.claim();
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

    private Claimed claim(Claim claim) {
        String id=claim.itemId();
        UUID attempt=claim.turn().attemptId();
        WorkItemTransitions.Observation observed=claim.observed();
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
            // Intake may have observed a newer policy while this effect was pending. Compare against
            // the decision which admitted this attempt, not that newer observational projection.
            WorkItemEvent admitted=history.stream().map(event->(WorkItemEvent)event.payload())
                    .filter(event->"PHASE_STARTED".equals(event.milestone()) && attempt.equals(event.progress().attemptId()))
                    .findFirst().orElseThrow(()->new IllegalStateException("Build attempt has no admission decision"));
            String refusal=refusal(c,claim,item,admitted);
            if(refusal!=null) { stop(c,history,item,attempt,refusal);return null; }
            return take(c,claim,history,admitted);
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        catch(java.io.IOException failure){throw new IllegalStateException("Cannot persist build dispatch",failure);}
    }
    /** The build may go: takes a slot, assembles the command and writes both down. Null when the assembly refused it. */
    private Claimed take(Connection c,Claim claim,List<dev.codespire.contract.event.EventEnvelope> history,WorkItemEvent admitted) throws SQLException,java.io.IOException {
        UUID attempt=claim.turn().attemptId();
        WorkItemEvent item=(WorkItemEvent)history.getLast().payload();
        WorkRunAssembly.Prepared prepared;
        Evidence check = claim.evidence();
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
        if (retry(admitted)) {
            RunCommand.ExecuteWorkRun command = prepared.command();
            RunCommand.ExecuteRun execution = command.execution();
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
        RunCommand.ExecuteWorkRun command=prepared.command().sentAt(reserve(c,new Reservation(claim.itemId(),attempt,prepared,target)));
        markClaimed(c,attempt,command);
        store.appendDecision(c,history,item.controlled(controlOf(c,item,command)).withMilestone("BUILD_DISPATCH_CLAIMED"),"build-claim:"+attempt);
        return new Claimed(command, target, WorkDispatch.stage(c, WorkDispatch.Kind.BUILD, attempt));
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
    private String refusal(Connection c,Claim claim,WorkItemEvent item,WorkItemEvent admitted) throws SQLException {
        WorkItemTransitions.Observation observed=claim.observed();
        String refusal=observed.evidence().failure()!=null?observed.evidence().failure():observed.artifacts().failure();
        if(refusal==null && (!transitions.select(observed,item).equals(admitted.policy()) || observed.policy().revision()!=admitted.policyRevision()))refusal="policy_changed_before_dispatch";
        if (refusal == null && retry(admitted)) refusal = retryRefusal(c, new RetryCheck(item, admitted, claim.evidence()));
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
