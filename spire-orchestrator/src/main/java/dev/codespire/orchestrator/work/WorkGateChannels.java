package dev.codespire.orchestrator.work;

import dev.codespire.contract.event.*;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.FixAuthorization;
import dev.codespire.orchestrator.factory.FixPermissionService;
import dev.codespire.orchestrator.provider.*;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import dev.codespire.worksource.SlashCommand;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

/** Channel authority is measured here; every accepted answer enters the same aggregate command. */
@ApplicationScoped
public class WorkGateChannels {
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkItemControl control;
    @Inject WorkSourceRegistry sources;
    @Inject RepositoryAccounts accounts;
    @Inject ProviderClients clients;
    @Inject FixPermissionService permissions;
    @Inject WorkLandObservations observations;
    @Inject WorkLandTransitions landTransitions;
    @Inject DataSource dataSource;
    @Inject WorkTicketCommands ticketCommands;
    @Inject WorkCommandReplies replies;

    public String tracker(WorkSourceRegistry.Source source,WorkSourceDelivery delivery) {
        return tracker(source,delivery,null);
    }

    String tracker(WorkSourceRegistry.Source source,WorkSourceDelivery delivery,WorkActivityPoller.Interval interval) {
        var signal=delivery.signal();var activity=signal.activity();
        String id=WorkItemIds.of(source.scm(),source.forgeOrigin(),source.repository(),signal.issue().ref());
        WorkItemEvent item=store.load(id);
        if(item==null || !item.sourceId().equals(source.id()) || !item.issue().ref().equals(signal.issue().ref()))return null;
        String key=activity.id();
        if(received(id,"tracker",key))return id;
<<<<<<< HEAD
        if (activity.retired()) {
            control.retire(id, key, switch (activity.retirement()) {
                case DELETED -> "Confirmed issue deletion";
                case TRANSFERRED -> "Confirmed issue transfer";
                case null -> "Confirmed issue deletion or transfer";
            });
            return id;
        }
        var answer=activity.answer();
        if(answer!=null && source.allowedActors().contains(activity.actorId())) {
            WorkGate gate;
            try {gate=transitions.gateFromHistory(id,answer.gateId());}
            catch(jakarta.ws.rs.NotFoundException absent){gate=null;}
            if(gate!=null && gate.generation()==answer.generation() && Objects.equals(gate.artifact(),answer.artifact())) {
                var result=transitions.answer(new ResolveGate(gate.id(),gate.version(),key,answer.approve(),null,
                        activity.actorId(),ResolveGate.Channel.TRACKER,answer.generation(),answer.artifact()));
                if(result.status()>=500)throw new jakarta.ws.rs.ServiceUnavailableException(result.reason());
                receipt(id,"tracker",key,"gate_answer:"+result.reason());return id;
            }
        }
        control.suspend(id,"tracker",key,activity.actorId(),null);return id;
=======
        if(activity.retired())control.trackerRetired(id,key,interval);
        else ticketCommands.accept(new WorkTicketCommands.Comment(item,source,activity,interval));
        return id;
>>>>>>> spire-base-19af91d72bf377028b555aa6f6023cdfcef6b89e
    }

    public boolean approvalAvailable(UUID repository) {
        return accounts.resolve(repository,ProviderRole.REVIEWER)
                .map(account->clients.pullRequestApprovalSource(account).available()).orElse(false);
    }

    public void activity(UUID repository,IntegrationEvent.RepositoryActivity activity,String delivery) {
        List<String> ids=new ArrayList<>();
        try(Connection c=dataSource.getConnection();var ps=c.prepareStatement("SELECT id FROM work_item WHERE repository_id=? AND workflow_status NOT IN ('retired','completed')")) {
            ps.setObject(1,repository);try(var rs=ps.executeQuery()){while(rs.next())ids.add(rs.getString(1));}
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        for(String id:ids) {
            WorkItemEvent item=store.load(id);var source=sources.get(item.sourceId()).orElseThrow();
            if(!source.repository().equals(activity.repo()) || !linked(item,activity))continue;
            if(received(id,"scm",delivery))continue;
            if(Set.of("merged","closed").contains(activity.kind())) {
                pullRequestClosed(item,activity,delivery);continue;
            }
            if("approval".equals(activity.kind())) {
                approval(item,source,activity,delivery);continue;
            }
            if("comment".equals(activity.kind()) && command(item,activity,delivery))continue;
            control.scmActivity(id,activity,delivery);
        }
    }

    /**
     * A factory or reviewer command on the pull request is a request to the bot, never a takeover. Only a person who was
     * read as not allowed falls through, and their comment counts as any other. When the permission could not be read the
     * command is recorded and nothing else happens: it moved no code, so a forge outage must not stop the work.
     *
     * @return whether the comment was a command and is settled
     */
    private boolean command(WorkItemEvent item,IntegrationEvent.RepositoryActivity activity,String delivery) {
        ActivityCommand typed=activity.command();
        if(typed==null && !activity.fixCommand())return false;
        String word=activity.fixCommand()?SlashCommand.FIX:typed.word();
        boolean bot=activity.attribution()!=null && activity.attribution().bot()
                || item.control()!=null && item.control().machine(activity.actorId())
                || control.currentMachine(item.repositoryId(),activity.actorId());
        boolean fix=SlashCommand.FIX.equals(word);
        if(bot && !fix)return false;
        // The /fix list decides /fix only; every other command needs the push access that the forge reports.
        FixAuthorization.Decision decision=fix?permissions.authorize(item.repositoryId(),activity.actorId())
                :permissions.authorizePush(item.repositoryId(),activity.actorId());
        if(!decision.allowed()) {
            boolean unread=Set.of(FixAuthorization.Reason.PERMISSION_UNAVAILABLE,FixAuthorization.Reason.REPOSITORY_UNAVAILABLE)
                    .contains(decision.reason());
            if(bot || !unread)return false;
            receipt(item.workItemId(),"scm",delivery,"command_permission_unknown");
        } else if(SlashCommand.answers(word))
            replies.refuse(new WorkCommandReplies.Refusal(item.workItemId(),"scm",delivery,word,"command_on_pull_request",
                    typed.unrestricted()?activity.commentId():null),null);
        // The reviewer's own webhook runs a command in a comment and answers there. It reads no review summary, so one
        // written there runs nothing.
        else receipt(item.workItemId(),"scm",delivery,fix?"authorized_fix":"authorized_command");
        return true;
    }

    static boolean linked(WorkItemEvent item,IntegrationEvent.RepositoryActivity activity) {
        var execution=item.progress().execution();
        if(activity.prId()>0) {
            if(execution==null || execution.pullRequest()==null || execution.pullRequest().number()!=activity.prId())return false;
            return activity.branch()==null || item.control()!=null && ("refs/heads/"+item.control().branch()).equals(activity.branch());
        }
        return "push".equals(activity.kind()) && item.control()!=null
                && ("refs/heads/"+item.control().branch()).equals(activity.branch());
    }

    /**
     * A merge or close on GitHub (M4 land, spec §7.8). The factory's own, sent as the recorded or the current bot,
     * belongs to the land effect, which records it (A2). Anyone else's is a fact about the item: a merge lands it with
     * that person as merger, a close stops it.
     */
    private void pullRequestClosed(WorkItemEvent item,IntegrationEvent.RepositoryActivity activity,String delivery) {
        String id=item.workItemId();
        if(item.control()!=null && item.control().machine(activity.actorId()) || control.currentMachine(item.repositoryId(),activity.actorId())) {
            receipt(id,"scm",delivery,"recorded_machine");return;
        }
        boolean merged="merged".equals(activity.kind());
        WorkLandTransitions.HandMerge merge=new WorkLandTransitions.HandMerge(delivery,activity.prId(),activity.mergedBy());
        var pending = merged ? observations.begin(item, merge) : null;
        if (merged && pending == null) return;
        WorkItemTransitions.Outcome result=merged?landTransitions.landedByHuman(id,merge):landTransitions.closedByHuman(id,delivery,activity.prId());
        // A merge the read could not confirm is kept and read again by the land sweep, never dead-lettered or dropped.
        if(merged && WorkLandObservations.unsettled(result)){observations.observe(item,merge,result.reason());return;}
        if(result.status()>=500)throw new jakarta.ws.rs.ServiceUnavailableException(result.reason());
        receipt(id,"scm",delivery,(merged?"landed:":"closed:")+result.reason());
        if (pending != null) observations.end(pending);
    }

    private void approval(WorkItemEvent item,WorkSourceRegistry.Source source,IntegrationEvent.RepositoryActivity activity,String delivery) {
        WorkGate gate=item.gate();
        if(!"waiting_approval".equals(item.workflowStatus()) || gate==null || !"OPEN".equals(gate.state()) || !"land".equals(gate.phase()))return;
        var account=accounts.resolve(item.repositoryId(),ProviderRole.REVIEWER).orElse(null);
        if(account==null)return;
        var approvals=clients.pullRequestApprovalSource(account);if(!approvals.available())return;
        // Both observations are live reads. The webhook's approval and head are not authority.
        var review=approvals.read(source.repository(),activity.prId(),activity.reviewId());
        var pr=clients.diffSource(account).fetchPullRequest(source.repository(),activity.prId());
        if(!review.approved() || !review.human() || !Objects.equals(review.actorId(),activity.actorId())
                || item.control()!=null && item.control().machine(review.actorId()))return;
        if(control.currentMachine(item.repositoryId(),review.actorId()))return;
        if(!pr.repo().equals(source.repository()) || pr.prId()!=activity.prId()
                || !Objects.equals(review.head(),pr.headCommit()) || !Objects.equals(gate.artifact(),pr.headCommit())
                || item.control()==null || !item.control().branch().equals(pr.sourceBranch()))return;
        long override=permissions.overrideRevision(item.repositoryId(),review.actorId());
        if(!permissions.authorizeApproval(item.repositoryId(),review.actorId()).allowed())return;
        // The reviewer binding and the person's override measured above belong to these reads; the answer refuses a change.
        var result=transitions.answer(new ResolveGate(gate.id(),gate.version(),delivery,true,null,review.actorId(),
                ResolveGate.Channel.PR_REVIEW,gate.generation(),pr.headCommit()),new WorkItemTransitions.Measured(source,override));
        if(result.status()>=500)throw new jakarta.ws.rs.ServiceUnavailableException(result.reason());
        receipt(item.workItemId(),"scm",delivery,"gate_answer:"+result.reason());
    }

    private boolean received(String id,String channel,String delivery) {
        try(Connection c=dataSource.getConnection()){return WorkItemControl.received(c,id,channel,delivery);}
        catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
    }
    private void receipt(String id,String channel,String delivery,String outcome) {
        try(Connection c=dataSource.getConnection()){WorkItemControl.receipt(c,id,channel,delivery,outcome);}
        catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
    }
}
