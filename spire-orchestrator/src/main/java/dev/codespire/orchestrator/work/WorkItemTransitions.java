package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.work.*;
import dev.codespire.worksource.WorkIssueLocation;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.ws.rs.NotFoundException;
import javax.sql.DataSource;
import java.time.Instant;
import java.sql.*;
import java.util.*;

/** Every continuation observes remote authority before acquiring registry locks. */
@ApplicationScoped
public class WorkItemTransitions {
    @Inject WorkSourceRegistry sources;
    @Inject WorkPolicyRegistry policies;
    @Inject WorkItemStore store;
    @Inject DataSource dataSource;
    @Inject WorkClock clock;
    @Inject WorkFixResume fixResume;
    @Inject dev.codespire.orchestrator.factory.BuildDefaults defaults;
    @Inject WorkPhaseCapability capability;
    @Inject WorkItemArtifacts storedArtifacts;
    @Inject WorkGateAnswers answers;
    @Inject WorkPhaseProgression phases;
    @Inject WorkRestart restart;
    public record Observation(WorkSourceRegistry.Source source, WorkPolicyRegistry.Policy policy, WorkEvidence evidence, WorkArtifacts.Evidence artifacts,WorkPreparation preparation) {
        public Observation(WorkSourceRegistry.Source source,WorkPolicyRegistry.Policy policy,WorkEvidence evidence) {
            this(source,policy,evidence,WorkArtifacts.Evidence.absent(),null);
        }
    }
    /**
     * {@code detail} names which rule refused a registration, for the one caller that must tell an
     * operator what to change; {@code retryAt} is when a tracker that refused the read for its rate limit answers again.
     */
    public record Outcome(int status,String reason,String detail,WorkItemEvent item,Instant retryAt) {
        public Outcome(int status,String reason,String detail,WorkItemEvent item) { this(status,reason,detail,item,null); }
        public Outcome(int status,String reason,WorkItemEvent item) { this(status,reason,null,item); }
        /** The response body every operator-facing endpoint returns: the reason, and the rule when one refused. */
        public java.util.Map<String,String> body() {
            return detail==null?java.util.Map.of("reason",reason):java.util.Map.of("reason",reason,"detail",detail);
        }
    }
    public record PhaseResult(UUID attemptId,boolean successful,long wallSeconds,long costMillicents,long calls,boolean usageKnown,WorkExecution execution) {
        public PhaseResult(UUID attemptId,boolean successful,long wallSeconds,long costMillicents,long calls,boolean usageKnown) {
            this(attemptId,successful,wallSeconds,costMillicents,calls,usageKnown,null);
        }
        public PhaseResult(UUID attemptId,boolean successful,long wallSeconds,long costMillicents,long calls) {
            this(attemptId,successful,wallSeconds,costMillicents,calls,true);
        }
    }

    WorkItemEvent admission(WorkItemEvent next,long historySize) {
        if(next.gate()==null && "capability_unavailable".equals(next.workflowStatus())
                && "approve".equals(next.policy().effective().get(WorkPolicy.Phase.valueOf(next.phase().toUpperCase(Locale.ROOT)))))
            return enter(next,historySize,false,clock.now(),WorkItemLifecycle.EntryMode.ORDINARY);
        return next;
    }

    WorkRestart.SourceState sourceState(String id) { return restart.sourceState(id); }
    public Outcome resume(String id,long expectedRevision,boolean readmit) {
        return restart.resume(id,expectedRevision,readmit);
    }

    @Inject WorkRestartClosure closures;
    @Inject WorkResumeLocks resumeLocks;

    Outcome resumeControlled(String id, WorkResumeDecision command) {
        return command.apply(id, this);
    }

    /** Regenerate and Start over have distinct admission rules but both enter normal intake under lock. */
    Outcome enterRegenerated(Connection c, List<EventEnvelope> history, WorkItemEvent fresh, String cause)
            throws SQLException, java.io.IOException {
        store.appendDecision(c, history, fresh, cause);
        List<EventEnvelope> regenerated = store.history(fresh.workItemId());
        WorkItemEvent next = enterPrepared(c, regenerated, fresh, false, clock.now(),
                entryMode(regenerated), WorkArtifacts.Evidence.absent());
        WorkItemEvent decided = decide(c, new Decision(store.history(fresh.workItemId()), next, "transition:" + UUID.randomUUID()));
        return new Outcome(200, decided.reason(), decided);
    }
    public Outcome complete(String id,PhaseResult result) { return phases.complete(id,result); }
    public Outcome verified(String id,dev.codespire.contract.event.RunVerification.RunWorkVerified result) {
        return phases.verified(id,result);
    }
    Outcome recordLateResult(String id,PhaseResult result) { return phases.recordLateResult(id,result); }
    Outcome advance(String id,long expected,Observation observed,boolean readmit,PhaseResult result) {
        return phases.advance(id,expected,observed,readmit,result);
    }

    /**
     * Appends a decision, and when it stops a land fix in progress, the hand-off after it (review of slice 7b): the
     * fix's pull request is still open, so a stopped item would refuse readmit and recheck alike and wait for good. The
     * stop stays in history, and the fix's land row is handed with the stop's reason as its note.
     *
     * @return the item as it now stands
     */
    WorkItemEvent decide(Connection c,Decision decision) throws SQLException,java.io.IOException {
        List<dev.codespire.contract.event.EventEnvelope> history=decision.history();
        WorkItemEvent next=decision.next();
        String cause=decision.cause();
        store.appendDecision(c,history,next,cause);
        List<WorkItemEvent> before=facts(history);
        WorkItemEvent reviewHanded=WorkReviewFixLifecycle.stopped(before,next,execution->WorkReviewFixRows.pushed(c,execution));
        if(reviewHanded!=null) {
            // A review fix stopped before the review of its pushed head: handed over at review, as a land fix is at land.
            store.appendDecision(c,store.history(next.workItemId()),reviewHanded,cause+":review-fix-stopped");
            WorkReviewFixRows.handed(c,WorkReviewFixLifecycle.request(before).progress().attemptId(),"review_fix_stopped",next.reason());
            return reviewHanded;
        }
        WorkItemEvent handed=WorkItemLifecycle.landFixStopped(before,next);
        if(handed==null)return next;
        store.appendDecision(c,store.history(next.workItemId()),handed,cause+":land-fix-stopped");
        UUID effect=before.reversed().stream().filter(event->"LAND_FIX_REQUESTED".equals(event.milestone())).findFirst().orElseThrow().progress().attemptId();
        try(PreparedStatement ps=c.prepareStatement("UPDATE work_land_effect SET state='handed',reason='land_fix_stopped',note=?,updated_at=now() WHERE effect_id=? AND state='fixing'")) {
            ps.setString(1,next.reason());ps.setObject(2,effect);ps.executeUpdate();
        }
        return handed;
    }
    /** A decision to append: the history it was made from, the item it records and the cause it is recorded under. */
    record Decision(List<dev.codespire.contract.event.EventEnvelope> history,WorkItemEvent next,String cause) {}
    static List<WorkItemEvent> facts(List<dev.codespire.contract.event.EventEnvelope> history) {
        return history.stream().map(event->(WorkItemEvent)event.payload()).toList();
    }
    /**
     * {@link WorkItemLifecycle.EntryMode#LAND_FIX} while this generation's latest land fix is in progress (A9), and
     * {@link WorkItemLifecycle.EntryMode#STEP} between the steps of a plan (M4 slice 3, decision 13).
     */
    static WorkItemLifecycle.EntryMode entryMode(List<dev.codespire.contract.event.EventEnvelope> history) {
        return WorkStepLifecycle.entryMode(facts(history));
    }
    interface Locked {
        Outcome apply(Connection c,List<dev.codespire.contract.event.EventEnvelope> history,WorkItemEvent item) throws SQLException,java.io.IOException;
    }
    /** Local serialization only, in the same lock order as an answer; no remote authority read decides a forge fact. */
    Outcome underLock(String id,Locked body) {
        WorkItemEvent reference=require(id);
        return QuarkusTransaction.requiringNew().call(()->{
            try(Connection c=dataSource.getConnection()) {
                WorkSourceRegistry.Source source=sources.get(c,reference.sourceId(),true).orElseThrow(NotFoundException::new);
                policies.get(c,source.repositoryId(),true);
                lockItem(c,id);List<dev.codespire.contract.event.EventEnvelope> history=store.history(id);
                return body.apply(c,history,(WorkItemEvent)history.getLast().payload());
            }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
            catch(java.io.IOException failure){throw new IllegalStateException("Cannot record the land outcome",failure);}
        });
    }

    private WorkItemEvent enter(WorkItemEvent item,long historySize,boolean approved,Instant now,WorkItemLifecycle.EntryMode mode) {
        return WorkItemLifecycle.enter(item,store.load(item.workItemId()),historySize,approved,now,
                capability.available(item,"intake".equals(item.phase())?"spec":item.phase()),UUID.randomUUID(),mode);
    }

    /** Whether {@code item} would begin its phase now, by the rules that enter it. Nothing is written. */
    boolean begins(WorkItemEvent item,long historySize,Instant now,WorkItemLifecycle.EntryMode mode) {
        return "active".equals(enter(item,historySize,false,now,mode).workflowStatus());
    }

    /**
     * Accept fetched manual evidence through each actual policy branch; never invent an executor result.
     *
     * @param mode {@link WorkItemLifecycle.EntryMode#LAND_FIX} while a land fix is in progress, which skips build and deliver gates (A9)
     */
    WorkItemEvent enterPrepared(Connection c,List<dev.codespire.contract.event.EventEnvelope> history,
                                        WorkItemEvent item,boolean approved,Instant now,WorkItemLifecycle.EntryMode mode,
                                        WorkArtifacts.Evidence evidence) throws SQLException,java.io.IOException {
        if ("land".equals(item.phase()) && WorkContinuedLand.continued(history))
            return WorkContinuedLand.enterContinued(item, history, approved, now, capability.explicitLand(item));
        boolean planApproved=approved && "plan".equals(item.phase());
        WorkItemEvent next=enter(item,history.size(),approved,now,mode);
        while("ARTIFACT_ACCEPTED".equals(next.milestone())) {
            if (PreparedPlanReview.needsPerson(next,planApproved,evidence))
                return dev.codespire.contract.work.WorkGateOpenings.approvalGate(next,store.load(next.workItemId()),
                        new WorkItemLifecycle.GateOpening(history.size(),now,UUID.randomUUID()));
            store.appendDecision(c,history,next,"artifact:"+next.preparation().binding()+":"+next.phase());
            history=store.history(next.workItemId());
            next=next.decision(next.policyRevision(),next.authority(),next.policy(),nextPhase(next.phase()),next.workflowStatus(),next.reason(),next.milestone(),next.gate(),next.progress());
            next=enter(next,history.size(),false,now,mode);
        }
        return next;
    }

    public Outcome answer(UUID gateId,long expectedVersion,String key,boolean approve,String note,String resolver) {
        WorkGate gate=gateFromHistory(gateItem(gateId),gateId);
        return answer(new ResolveGate(gateId,expectedVersion,key,approve,note,resolver,ResolveGate.Channel.DASHBOARD,gate.generation(),gate.artifact()));
    }

    public Outcome answer(ResolveGate command) {
        return answer(command, null);
    }

    /**
     * What a channel measured before it answered: the source it read, then the person's override revision, both read
     * before it checked the reviewer binding and the person's access.
     */
    public record Measured(WorkSourceRegistry.Source source, long overrideRevision) {}

    /** @param measured any change to it after the channel's read is retried, so the channel measures again. */
    public Outcome answer(ResolveGate command, Measured measured) {
        return answer(command, measured, null);
    }

    Outcome answer(ResolveGate command, Measured measured, WorkActivityPoller.Interval interval) {
        return answers.answer(command, measured, interval);
    }

    public void expire(UUID gateId) {
        String id=gateItem(gateId);WorkItemEvent reference=require(id);
        QuarkusTransaction.requiringNew().run(()-> {
            try(Connection c=dataSource.getConnection()) {
                // Projection foreign keys also acquire registry locks. Keep the same order as an answer.
                // Expiry needs local serialization, never a successful remote authority read.
                var source=sources.get(c,reference.sourceId(),true).orElseThrow(NotFoundException::new);
                policies.get(c,source.repositoryId(),true);
                lockItem(c,id);var history=store.history(id);WorkItemEvent item=(WorkItemEvent)history.getLast().payload();
                WorkGate gate=item.gate();
                if(gate==null || !gate.id().equals(gateId) || !"OPEN".equals(gate.state()) || gate.expiresAt()==null || clock.now().isBefore(gate.expiresAt()))return;
                decide(c,new Decision(history,expire(item,gate),"gate-expiry:"+gateId));
            }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
            catch(java.io.IOException failure){throw new IllegalStateException("Cannot encode gate expiry",failure);}
        });
    }

    WorkItemEvent expire(WorkItemEvent item,WorkGate gate) {
        return state(item,"stopped","gate_expired","WORK_ITEM_REFUSED",gate.resolve("EXPIRED",null,null,null),item.progress().reserve(false));
    }
    public WorkGate gateFromHistory(String id,UUID gateId) {
        return gateFromHistory(store.history(id), gateId);
    }
    static WorkGate gateFromHistory(List<EventEnvelope> history, UUID gateId) {
        // External completion clears the current pointer and supersedes every outstanding decision.
        boolean closed = false;
        for (var envelope : history.reversed()) {
            WorkItemEvent fact = (WorkItemEvent) envelope.payload();
            if (WorkItemLifecycle.TICKET_CLOSED.equals(fact.milestone())) closed = true;
            WorkGate gate = fact.gate();
            if (gate != null && gateId.equals(gate.id()))
                return closed && "OPEN".equals(gate.state())
                        ? gate.resolve("SUPERSEDED", null, "system", WorkItemLifecycle.EXTERNAL_CLOSURE, null) : gate;
        }
        throw new NotFoundException();
    }
    public String gateItem(UUID gate) {
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("SELECT work_item_id FROM work_item_gate WHERE id=?")) {
            ps.setObject(1,gate);try(ResultSet rs=ps.executeQuery()){if(!rs.next())throw new NotFoundException();return rs.getString(1);}
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
    }
    WorkItemEvent require(String id) {
        WorkItemEvent item=store.load(id);if(item==null)throw new NotFoundException();return item;
    }
    static WorkItemEvent.Authority authority(WorkSourceRegistry.Source source) {
        // Bind stable tracker IDs only. Length prefixes keep arbitrary provider IDs unambiguous.
        StringBuilder actors = new StringBuilder();
        source.allowedActors().stream().sorted().forEach(id -> actors.append(id.length()).append(':').append(id));
        return new WorkItemEvent.Authority(source.accountId(), source.version().source(), source.version().account(),
                source.version().repository(), WorkPreparation.digest(actors.toString()));
    }
    static WorkItemEvent state(WorkItemEvent item,String status,String reason,String milestone,WorkGate gate,WorkProgress progress) {
        return item.decision(item.policyRevision(),item.authority(),item.policy(),item.phase(),status,reason,milestone,gate,progress);
    }
    static String nextPhase(String phase) {
        return switch(phase){case "intake"->"spec";case "spec"->"plan";case "plan"->"build";case "build"->"verify";
            case "verify"->"deliver";case "deliver"->"review";case "review"->"land";case "land"->"complete";default->throw new IllegalArgumentException("Unknown work phase");};
    }

    public Observation observe(UUID sourceId, WorkIssueLocation issue) { return restart.observe(sourceId,issue); }
    public Observation observe(WorkItemEvent item) { return restart.observe(item); }

    /**
     * One more condition to test under the item lock, beside revision, status, attempts and gate.
     *
     * <p>The automatic path needs it: its coordinates come from a repository's saved build setup, read
     * before a forge call it then waits on. Comparing that setup's revision anywhere but inside this
     * lock is a comparison of two things that were never true at the same moment.
     *
     * @return the refusal reason, or null to continue
     */
    public interface Precondition { String refuse(Connection c) throws SQLException; }

    public Outcome prepare(String id,long expectedRevision,WorkPreparation preparation) {
        return prepare(id,expectedRevision,preparation,c->null);
    }

    public Outcome prepare(String id,long expectedRevision,WorkPreparation preparation,Precondition precondition) {
        return restart.prepare(id,expectedRevision,preparation,precondition);
    }

    public WorkPolicy.Selection select(Observation observed, WorkItemEvent item) {
        return select(observed.source(),observed.policy(),observed.evidence(),item);
    }

    public WorkPolicy.Selection select(WorkSourceRegistry.Source source, WorkPolicyRegistry.Policy policy,
                                       WorkEvidence evidence, WorkItemEvent item) {
        return WorkPolicy.select(evidence.labels(),new WorkPolicy.Rules(source.allowedActors(),policy.mappings(),policy.ceiling()),
                item==null?WorkPolicy.Admission.NONE:item.admission());
    }

    /** Same lock order as registration and intake: repository/account/source, policy, item. */
    public boolean current(Connection c, Observation observed) throws SQLException {
        return current(c, observed.source(), observed.policy().revision());
    }

    boolean current(Connection c, WorkSourceRegistry.Source observed, long policyRevision) throws SQLException {
        WorkSourceRegistry.Source current=sources.get(c,observed.id(),true).orElse(null);
        return current!=null && current.repositoryId().equals(observed.repositoryId()) && current.version().equals(observed.version())
                && current.accountId().equals(observed.accountId())
                && current.allowedActors().equals(observed.allowedActors())
                && current.enabled()==observed.enabled()
                && policies.get(c,current.repositoryId(),true).revision()==policyRevision;
    }

    static void lockItem(Connection c,String id) throws SQLException {
        try(PreparedStatement ps=c.prepareStatement("SELECT pg_advisory_xact_lock(hashtextextended(?,0))")) {
            ps.setString(1,id);ps.execute();
        }
    }
}
