package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.*;
import dev.codespire.worksource.WorkIssueLocation;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.ws.rs.NotFoundException;
import jakarta.ws.rs.ServiceUnavailableException;
import javax.sql.DataSource;
import java.time.Instant;
import java.sql.*;
import java.util.*;

import static dev.codespire.orchestrator.work.WorkItemTransitions.*;

/** Source history and eligibility for resuming, readmitting or replacing a preparation. */
@ApplicationScoped
class WorkRestart {
    @Inject WorkItemTransitions transitions;
    @Inject WorkSourceRegistry sources;
    @Inject WorkPolicyRegistry policies;
    @Inject WorkItemStore store;
    @Inject DataSource dataSource;
    @Inject WorkClock clock;
    @Inject WorkArtifacts artifacts;
    @Inject dev.codespire.orchestrator.factory.WorkRunAssembly runAssembly;
    /** Check the same history before remote reads and again under the lock before committing. */
    record SourceState(WorkItemEvent item, boolean retired) {}

    SourceState sourceState(String id) {
        var history = store.history(id);
        if (history.isEmpty()) throw new NotFoundException();
        return new SourceState((WorkItemEvent) history.getLast().payload(), WorkItemStore.retired(history));
    }

    public Outcome resume(String id,long expectedRevision,boolean readmit) {
        var source = sourceState(id);
        WorkItemEvent item = source.item();
        if (source.retired()) return new Outcome(409, "readmission_unavailable", item);
        return transitions.advance(id,expectedRevision,observe(item),readmit,null);
    }

    Outcome resumeControlled(String id,long expected,Observation observed,String subject,String note,String head) {
        return QuarkusTransaction.requiringNew().call(()->{
            try(Connection c=dataSource.getConnection()) {
                if(!transitions.current(c,observed))return new Outcome(503,"authority_changed_during_read",transitions.require(id));
                lockItem(c,id);var history=store.history(id);var item=(WorkItemEvent)history.getLast().payload();
                if(history.size()!=expected)return new Outcome(409,"work_item_changed",item);
                if(!"suspended".equals(item.workflowStatus()))return new Outcome(409,"resume_requires_suspended_item",item);
                Outcome refused=WorkReadmission.resumeRefusal(c,history,item);
                if(refused!=null)return refused;
                if(!Objects.equals(item.preparation(),observed.preparation()))return new Outcome(503,"artifacts_changed_during_read",item);
                var p=item.progress();
                var fresh=new WorkProgress(null,null,null,false,null,p.runs(),p.steps(),p.wallSeconds(),p.costMillicents(),p.calls(),p.usageUnknown(),null);
                var recorded=item.control()==null?new WorkControl(null,null,null,null,null,null,null,null):item.control();
                var next=item.decision(observed.policy().revision(),authority(observed.source()),transitions.select(observed,item),"intake",
                        "awaiting_input","operator_resumed","OPERATOR_RESUMED",null,fresh).readmit()
                        .controlled(recorded.action(subject,note,head)).withMilestone("OPERATOR_RESUMED");
                String expectedHead=item.progress().execution()!=null && item.progress().execution().pullRequest()!=null
                        ?item.progress().execution().head():item.preparation()==null?null:item.preparation().baseCommit();
                if(!Objects.equals(head,expectedHead) || observed.artifacts().failure()!=null)
                    // A generated item writes its draft again with it: an approved draft without its preparation has no way on.
                    next=WorkDraftLifecycle.unprepared(next).withMilestone("OPERATOR_RESUMED");
                store.appendDecision(c,history,next,"operator-resume:"+UUID.randomUUID());history=store.history(id);
                next=transitions.enterPrepared(c,history,next,false,clock.now(),WorkItemLifecycle.EntryMode.ORDINARY,observed.artifacts());history=store.history(id);
                store.appendDecision(c,history,next,"resume-transition:"+UUID.randomUUID());
                return new Outcome(200,next.reason(),next);
            }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
            catch(java.io.IOException failure){throw new IllegalStateException("Cannot persist operator resume",failure);}
        });
    }

    /**
     * Why a recheck may not continue this item: it stopped or is running, so only readmission may; or land handed it
     * over, where only Retry land goes on, with a note and the verified head (A3). Null when it may.
     */
    static Outcome recheckRefusal(List<EventEnvelope> history, WorkItemEvent item) {
        if (WorkItemStore.retired(history)) return new Outcome(409, "readmission_unavailable", item);
        if(Set.of("active","waiting_approval","not_eligible","stopped","failed","retired","suspended","completed").contains(item.workflowStatus()))
            return new Outcome(409,"explicit_readmission_required",item);
        if(WorkItemLifecycle.landHandedOver(item))return new Outcome(409,"retry_land_required",item);
        // A plan whose every step was empty has nothing left to build: a recheck would start a step past its end.
        if(WorkStepLifecycle.NO_CHANGE.equals(item.reason()))return new Outcome(409,"explicit_readmission_required",item);
        return null;
    }
    public Observation observe(UUID sourceId, WorkIssueLocation issue) {
        WorkSourceRegistry.Source source=sources.get(sourceId).orElseThrow(()->new ServiceUnavailableException("Work source missing"));
        WorkPolicyRegistry.Policy policy=policies.get(source.repositoryId());
        WorkEvidence evidence=source.enabled()?WorkEvidence.collect(()->sources.client(source),issue,null)
                :new WorkEvidence(issue,List.of(),"source_unavailable");
        return new Observation(source,policy,evidence);
    }

    public Observation observe(WorkItemEvent item) {
        Observation observed=observe(item.sourceId(),item.issue());
        return new Observation(observed.source(),observed.policy(),observed.evidence(),
                observed.evidence().failure()==null?artifacts.observe(observed.source(),item.workItemId(),item.preparation()):WorkArtifacts.Evidence.absent(),item.preparation());
    }

    public Outcome prepare(String id,long expectedRevision,WorkPreparation preparation,Precondition precondition) {
        var source = sourceState(id);
        WorkItemEvent item = source.item();
        if (source.retired()) return new Outcome(409, "preparation_unavailable", item);
        Observation observed=observe(item.sourceId(),item.issue());
        WorkArtifacts.Evidence prepared=artifacts.observe(observed.source(),id,preparation);
        if(observed.evidence().failure()!=null)return new Outcome(503,observed.evidence().failure(),item);
        if(prepared.failure()!=null)return new Outcome("artifacts_unavailable".equals(prepared.failure())?503:409,prepared.failure(),prepared.detail(),item);
        return QuarkusTransaction.requiringNew().call(()-> {
            try(Connection c=dataSource.getConnection()) {
                if(!transitions.current(c,observed))return new Outcome(503,"authority_changed_during_read",transitions.require(id));
                lockItem(c,id);var history=store.history(id);WorkItemEvent current=(WorkItemEvent)history.getLast().payload();
                if(history.size()!=expectedRevision)return new Outcome(409,"work_item_changed",current);
                if(WorkItemStore.retired(history) || Set.of("active","retired","suspended","completed").contains(current.workflowStatus()))return new Outcome(409,"preparation_unavailable",current);
                if (WorkItemStop.byOperator(current)) return new Outcome(409,"explicit_readmission_required",current);
                // The factory writes a generated item's specification and plan: a copied task beside its draft wedges it (A7).
                if(current.draft()!=null)return new Outcome(409,"preparation_generated",current);
                try(PreparedStatement ps=c.prepareStatement("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=? AND generation=?")) {
                    ps.setString(1,id);ps.setLong(2,current.generation());try(ResultSet rs=ps.executeQuery()) {
                        rs.next();if(rs.getLong(1)>0)return new Outcome(409,"explicit_readmission_required",current);
                    }
                }
                String refused=precondition.refuse(c);
                if(refused!=null)return new Outcome(409,refused,current);
                WorkPolicy.Selection selection=transitions.select(observed,current);
                runAssembly.validate(observed.source(),preparation,dev.codespire.orchestrator.factory.WorkRunAssembly.composedTask(selection,prepared));
                if(current.gate()!=null && "OPEN".equals(current.gate().state())) {
                    current=state(current,"awaiting_input","artifacts_replaced","GATE_SUPERSEDED",current.gate().resolve("SUPERSEDED",preparation.registeredBy(),null,null),current.progress().reserve(false));
                    store.appendDecision(c,history,current,"preparation-replaced:"+UUID.randomUUID());history=store.history(id);
                }
                WorkItemEvent next=current.decision(observed.policy().revision(),authority(observed.source()),selection,"intake","awaiting_input","artifacts_registered","ARTIFACTS_REGISTERED",null,current.progress().reserve(false)).prepared(preparation);
                store.appendDecision(c,history,next,"preparation:"+UUID.randomUUID());history=store.history(id);
                next=transitions.enterPrepared(c,history,next,false,clock.now(),WorkItemLifecycle.EntryMode.ORDINARY,prepared);history=store.history(id);
                store.appendDecision(c,history,next,"prepared-transition:"+UUID.randomUUID());
                // In THIS transaction, so a registration that rolls back does not leave the screen
                // claiming the item is healthy. Every registration clears it, not only the sweep's:
                // preparation health answers "why has nothing been prepared", and something now is.
                try(PreparedStatement ps=c.prepareStatement(
                        "DELETE FROM work_item_preparation_attempt WHERE work_item_id=? AND generation=?")) {
                    ps.setString(1,id);ps.setLong(2,next.generation());ps.executeUpdate();
                }
                return new Outcome(200,next.reason(),next);
            }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
            catch(java.io.IOException failure){throw new IllegalStateException("Cannot encode preparation",failure);}
        });
    }

}
