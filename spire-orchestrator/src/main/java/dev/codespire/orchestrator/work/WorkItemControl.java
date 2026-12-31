package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.ActivityAttribution;
import dev.codespire.contract.event.EventEnvelope;
import dev.codespire.contract.event.IntegrationEvent.RepositoryActivity;
import dev.codespire.contract.work.*;
import io.quarkus.narayana.jta.QuarkusTransaction;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

/** Human takeover commits revocation and invalidation with the aggregate decision. */
@ApplicationScoped
public class WorkItemControl {
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkSourceRegistry sources;
    @Inject WorkPolicyRegistry policies;
    @Inject WorkItemTransitions transitions;
    @Inject WorkItemStops stops;
    @Inject WorkLandRecovery recovery;
    @Inject WorkLandRetry landRetry;
    @Inject WorkLandReads landReads;
    @Inject dev.codespire.orchestrator.repository.RepositoryAccounts accounts;
    @Inject WorkResumePreview previews;
    @Inject WorkRestartClosure closures;

    public record ResumeRequest(ResumeOptions.Choice choice, long expectedRevision, String binding, String note) {
        public ResumeRequest {
            if (choice == null || expectedRevision < 1 || binding == null || binding.isBlank() || note == null || note.isBlank())
                throw new jakarta.ws.rs.BadRequestException("Choose an option from a current preview and write a resume note");
            note = note.strip();
        }
    }

    public WorkItemTransitions.Outcome resume(String id, String subject, ResumeRequest request) {
        if (subject == null || subject.isBlank()) throw new jakarta.ws.rs.ForbiddenException();
        var source = transitions.sourceState(id);
        WorkItemEvent reference = source.item();
        if (source.retired()) return new WorkItemTransitions.Outcome(409, "readmission_unavailable", reference);
        if (!"suspended".equals(reference.workflowStatus()))
            return new WorkItemTransitions.Outcome(409, "resume_requires_suspended_item", reference);
        if (store.history(id).size() != request.expectedRevision())
            return new WorkItemTransitions.Outcome(409, "work_item_changed", reference);
        WorkResumePreview.Checked before = previews.observe(id);
        WorkItemTransitions.Outcome result = transitions.resumeControlled(id, new WorkResumeDecision(subject, request, before));
        if (result.status() != 202) return result;
        closures.send(result.item(), before);
        WorkResumePreview.Checked after = previews.observe(id);
        if (!after.closure().confirmed()) return new WorkItemTransitions.Outcome(409, "restart_close_uncertain", result.item());
        if (!before.eventId().equals(after.eventId()) || before.setupRevision() != after.setupRevision()
                || !before.preview().targets().configuredBase().equals(after.preview().targets().configuredBase())
                || !before.preview().targets().preparedBase().equals(after.preview().targets().preparedBase())
                || !before.closure().digest().equals(after.closure().digest())
                || !before.observation().source().version().equals(after.observation().source().version())
                || before.observation().policy().revision() != after.observation().policy().revision()
                || !before.observation().evidence().resumeFacts().equals(after.observation().evidence().resumeFacts())
                || !before.observation().artifacts().equals(after.observation().artifacts()))
            return new WorkItemTransitions.Outcome(409, "resume_preview_changed", result.item());
        ResumeRequest confirmed = new ResumeRequest(request.choice(), request.expectedRevision(), after.preview().binding(), request.note());
        return transitions.resumeControlled(id, new WorkResumeDecision(subject, confirmed, after));
    }

    /**
     * Retry land on an item land handed over (spec §7.6, A3). The open pull request's head is read through the lander before
     * any lock, as every forge read is; the transition compares it with the verified head under the lock.
     */
    public WorkItemTransitions.Outcome retryLand(LandRequest request) {
        validateOperator(request);
        List<EventEnvelope> history = store.history(request.id());
        if (history.isEmpty()) throw new jakarta.ws.rs.NotFoundException();
        WorkItemEvent reference = (WorkItemEvent) history.getLast().payload();
        if (history.size() != request.expected()) return new WorkItemTransitions.Outcome(409, "work_item_changed", reference);
        WorkLandReads.Head head=landReads.pullRequestHead(reference);
        if(head.refused()!=null)return head.refused();
        WorkItemTransitions.Observation observed=transitions.observe(reference);
        if(observed.evidence().failure()!=null)return new WorkItemTransitions.Outcome(503,observed.evidence().failure(),reference);
        if (observed.artifacts().failure() != null)
            return new WorkItemTransitions.Outcome(WorkArtifacts.UNAVAILABLE.equals(observed.artifacts().failure()) ? 503 : 409,
                    observed.artifacts().failure(), observed.artifacts().detail(), reference);
        return landRetry.controlled(request,observed,head.sha());
    }
    public WorkItemTransitions.Outcome recoverLand(LandRequest request) {
        validateOperator(request);
        return recovery.recover(request);
    }

    /** Stop is independent of the external reads needed to retry land. */
    public WorkItemTransitions.Outcome stopLand(LandRequest request) {
        if (request == null || request.expected() < 1)
            throw new jakarta.ws.rs.BadRequestException("The current work-item revision is required");
        validateOperator(request);
        if (!WorkItemStore.validId(request.id()))
            throw new jakarta.ws.rs.BadRequestException("Invalid work item id");
        return stops.stop(request);
    }
    /** A land command: the item, the revision the operator saw, the verified operator and their note. */
    public record LandRequest(String id,long expected,String subject,String note) {}
    /** Land commands are audited, so they need a verified operator and a note, like resume. */
    private void validateOperator(LandRequest request) {
        if(request.subject()==null || request.subject().isBlank() || request.note()==null || request.note().isBlank())
            throw new jakarta.ws.rs.BadRequestException("A verified operator and a note are required");
    }

    void scmActivity(String id,RepositoryActivity activity,String delivery) {
        change(id,new Activity("scm",delivery,activity.actorId(),activity.head(),false,activity.attribution(),activity.kind()),null);
    }
    public void suspend(String id,String channel,String delivery,String actor,String head) {
        change(id,new Activity(channel,delivery,actor,head,false,null,head==null?null:"push"),null);
    }
    public void retire(String id,String delivery,String reason) {
        trackerRetired(id, delivery, reason, null);
    }
    /**
     * The repository's CURRENT reviewer and factory identities, not only the ones recorded at build claim: a
     * registration rotated after the claim is still the bot, and its activity is still machine activity
     * (review of PR #196, security/H-1; M4 land, A10).
     */
    boolean currentMachine(UUID repository,String actor) {
        if(actor==null || actor.isBlank())return false;
        for(dev.codespire.orchestrator.provider.ProviderRole role:List.of(dev.codespire.orchestrator.provider.ProviderRole.REVIEWER,dev.codespire.orchestrator.provider.ProviderRole.FACTORY))
            if(accounts.resolve(repository,role).map(account->actor.equals(account.botAccountId())).orElse(false))return true;
        return false;
    }
    /** The tracker says the ticket was deleted or moved. */
    void trackerRetired(String id,String delivery,String reason,WorkActivityPoller.Interval interval) {
        change(id,new Activity("tracker",delivery,null,null,true,null,Objects.requireNonNull(reason)),interval);
    }
    /** What the factory did with one tracker delivery. */
    record TrackerReceipt(String itemId,String delivery,String outcome) {}
    /**
     * A comment on the ticket is recorded and changes nothing (artyomsv/code-spire#614): only a push to the branch or an
     * activity on the pull request is a takeover.
     */
    void trackerComment(TrackerReceipt written,WorkActivityPoller.Interval interval) {
        String id=written.itemId();
        QuarkusTransaction.requiringNew().run(()->{
            try(Connection c=dataSource.getConnection()) {
                WorkItemTransitions.lockItem(c,id);
                if(interval!=null && !interval.current(c,id))return;
                receipt(c,id,"tracker",written.delivery(),written.outcome());
            }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        });
    }

    private record Activity(String channel,String delivery,String actor,String head,boolean retired,ActivityAttribution attribution,String kind) {
        boolean bot() { return attribution!=null && attribution.bot(); }
        boolean duringTakeover(WorkItemEvent item) {
            return "scm".equals(channel) && "suspended".equals(item.workflowStatus())
                    && "human_takeover".equals(item.reason());
        }
    }

    private enum Identity { MACHINE, UNCONFIRMED }

    private record Change(WorkItemEvent reference,Activity activity,Identity identity,boolean reviewHeadMoved) {}

    private void change(String id,Activity activity,WorkActivityPoller.Interval interval) {
        WorkItemEvent reference=store.load(id);
        if(reference==null)return;
        // Forge account reads precede the source, policy and item locks.
        Identity identity=!activity.retired() && !"tracker".equals(activity.channel())
                && currentMachine(reference.repositoryId(),activity.actor()) ? Identity.MACHINE : Identity.UNCONFIRMED;
        boolean moved=identity!=Identity.MACHINE && reviewHeadMoved(reference,activity);
        Change change=new Change(reference,activity,identity,moved);
        QuarkusTransaction.requiringNew().run(()->changeLocked(change,interval));
    }

    // A delayed push can name an obsolete commit. Confirm the open PR's head before taking locks.
    private boolean reviewHeadMoved(WorkItemEvent item,Activity activity) {
        if(!activity.bot() || !"push".equals(activity.kind()) || !"review".equals(item.phase())
                || !"active".equals(item.workflowStatus()) || item.control()==null || item.control().machine(activity.actor()))return false;
        WorkExecution execution=item.progress().execution();
        if(execution==null || execution.pullRequest()==null || execution.head()==null
                || execution.head().equals(activity.head()))return false;
        var live=landReads.readPullRequest(item,execution.pullRequest().number());
        return live!=null && "open".equals(live.state()) && !live.merged() && live.headSha()!=null
                && !live.headSha().isBlank() && !execution.head().equals(live.headSha());
    }

    private void changeLocked(Change change,WorkActivityPoller.Interval interval) {
        WorkItemEvent reference=change.reference();
        Activity activity=change.activity();
        String id=reference.workItemId(),channel=activity.channel(),delivery=activity.delivery();
        try(Connection c=dataSource.getConnection()) {
            var source=sources.get(c,reference.sourceId(),true).orElseThrow();
            policies.get(c,source.repositoryId(),true);
            WorkItemTransitions.lockItem(c,id);
            if(interval!=null && !interval.current(c,id))return;
            var history=store.history(id);var item=(WorkItemEvent)history.getLast().payload();
            if(received(c,id,channel,delivery))return;
            ActivityResult result=WorkItemStore.retired(history) ? new ActivityResult("already_retired",null) : activityResult(item,change);
            if(result.next()!=null)store.appendDecision(c,history,result.next(),"activity:"+channel+":"+delivery);
            receipt(c,id,channel,delivery,result.outcome());
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        catch(java.io.IOException failure){throw new IllegalStateException("Cannot record work control",failure);}
    }

    private record ActivityResult(String outcome,WorkItemEvent next) {}

    private static ActivityResult activityResult(WorkItemEvent item,Change change) {
        Activity activity=change.activity();
        if("retired".equals(item.workflowStatus()))return new ActivityResult("already_retired",null);
        if(activity.retired())return new ActivityResult("retired",decision(item,activity));
        if("stopped".equals(item.workflowStatus()))return new ActivityResult("already_stopped",null);
        if("completed".equals(item.workflowStatus()))return new ActivityResult("already_completed",null);
        var control=item.control();
        String actor=activity.actor();
        if(change.identity()==Identity.MACHINE || control!=null && ("tracker".equals(activity.channel())
                ?control.trackerMachine(actor):control.machine(actor)))return new ActivityResult("recorded_machine",null);
        if(activity.duringTakeover(item)) {
            // Resume compares history size under the item lock. Even an exempt sender can
            // invalidate its head read. Keep the original takeover control intact.
            WorkItemEvent update="push".equals(activity.kind())?item.withMilestone("BRANCH_UPDATED"):null;
            return new ActivityResult(activity.bot()?"ignored_bot":"already_suspended",update);
        }
        if(activity.bot()) {
            WorkItemEvent next=change.reviewHeadMoved() && WorkReview.sameAttempt(change.reference(),item)
                    ?WorkReviewFixLifecycle.handed(item,"review_fix_head_moved",item.progress().execution()):null;
            return new ActivityResult("ignored_bot",next);
        }
        return new ActivityResult("suspended",decision(item,activity));
    }

    private static WorkItemEvent decision(WorkItemEvent item,Activity activity) {
        String channel=activity.channel(),delivery=activity.delivery(),actor=activity.actor(),head=activity.head();
        boolean retired=activity.retired();
        WorkGate gate=item.gate();
        if(gate!=null && "OPEN".equals(gate.state()))gate=gate.resolve("SUPERSEDED",actor,channel,delivery,null);
        WorkControl control=item.control()==null?new WorkControl(null,null,null,null,null,null,null,null):item.control();
        control=control.action(actor,retired?activity.kind():
                "Human activity observed; publication already in progress may complete",head);
        var attribution=activity.attribution();
        if(!retired && attribution!=null)
            control=control.withTakeover(new WorkControl.Takeover(attribution.login(),attribution.action()));
        return WorkItemLifecycle.state(item,retired?"retired":"suspended",retired?"issue_retired":"human_takeover",
                retired?"WORK_ITEM_RETIRED":"HUMAN_TAKEOVER",gate,item.progress().reserve(false))
                .controlled(control);
    }
    static boolean received(Connection c,String id,String channel,String delivery)throws SQLException {
        try(var ps=c.prepareStatement("SELECT 1 FROM work_activity_receipt WHERE work_item_id=? AND channel=? AND delivery_id=?")) {
            ps.setString(1,id);ps.setString(2,channel);ps.setString(3,delivery);try(var rs=ps.executeQuery()){return rs.next();}
        }
    }
    /** @return whether this call recorded the delivery; false when it already had a receipt */
    static boolean receipt(Connection c,String id,String channel,String delivery,String outcome)throws SQLException {
        try(var ps=c.prepareStatement("INSERT INTO work_activity_receipt(work_item_id,channel,delivery_id,outcome) VALUES (?,?,?,?) ON CONFLICT DO NOTHING")) {
            ps.setString(1,id);ps.setString(2,channel);ps.setString(3,delivery);ps.setString(4,outcome);return ps.executeUpdate()==1;
        }
    }
}
