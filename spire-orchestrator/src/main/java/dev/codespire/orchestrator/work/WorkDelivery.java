package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.RunPublicationParked;
import dev.codespire.contract.port.PullRequestSink;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.*;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.factory.*;
import dev.codespire.orchestrator.provider.*;
import dev.codespire.orchestrator.repository.RepositoryAccounts;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import javax.sql.DataSource;
import java.sql.*;
import java.time.Instant;
import java.util.*;

/** Publish a deliverable retained head (WorkExecution.deliverable), then propose it. Each external write follows a durable claim. */
@ApplicationScoped
public class WorkDelivery {
    @Inject DataSource dataSource;
    @Inject WorkDispatch sends;
    @Inject WorkHeldProposals held;
    static final Set<String> HELD = Set.of("suspended", "retired", "stopped");
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkClock clock;
    @Inject WorkSourceRegistry sources;
    @Inject WorkPolicyRegistry policies;
    @Inject MachineAccounts accounts;
    @Inject RepositoryAccounts repositoryAccounts;
    @Inject ProviderClients clients;
    @Inject FactoryRunProjection runs;
    @Inject WorkPublicationTransport transport;
    @Inject ObjectMapper mapper;
    @Inject EncryptionService encryption;
    @Inject WorkLandFixes landFixes;
    @Inject WorkStepSummaries summaries;
    @Inject WorkDeliveryReadiness readiness;
    @Inject WorkDeliveryPermits permits;
    @Inject dev.codespire.orchestrator.operator.OperatorDirectory operators;
    record Effect(UUID attempt,String item,long generation,String run,String state,Instant expires,byte[] request) {}
    /** @param kept a land fix's pull request, which the push updated: delivery completes on it and opens none (M4 land) */
    record Claim(RunCommand.PublishWorkRun permit,PullRequestSink sink,PullRequestSink.NewPullRequest request,PullRequestRef kept, UUID token) {}
    public boolean available(WorkItemEvent item,String phase) {
        WorkExecution execution=item.progress().execution();
        if(execution==null)return false;
        if("review".equals(phase))return execution.pullRequest()!=null && repositoryAccounts.resolve(item.repositoryId(),ProviderRole.REVIEWER).isPresent();
        if(!"deliver".equals(phase) || !execution.deliverable())return false;
        var account=accounts.resolve(item.repositoryId());if(account.isEmpty())return false;
        String mode=item.policy().effective().get(WorkPolicy.Phase.DELIVER);
        return "pr".equals(mode) || "draft_pr".equals(mode) && clients.pullRequestSink(account.get()).supportsDrafts();
    }
<<<<<<< HEAD

    private volatile UUID cursor = new UUID(0, 0);

=======
>>>>>>> spire-base-1ad91fa325205032d9e85ecd309ca5178145bf23
    @Scheduled(every="${spire.work-delivery-interval:5s}",concurrentExecution=Scheduled.ConcurrentExecution.SKIP)
    public void drain() {
        sends.recoverDelivery();
        List<UUID> ids=new ArrayList<>();
<<<<<<< HEAD
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("SELECT attempt_id FROM work_delivery_effect WHERE state NOT IN ('delivered','refused') AND (not_before IS NULL OR not_before<=now()) ORDER BY (attempt_id <= ?), attempt_id LIMIT 20")) {
            ps.setObject(1, cursor);
            try (var rs=ps.executeQuery()) { while(rs.next())ids.add(rs.getObject(1,UUID.class)); }
=======
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("""
                WITH active AS (
                    SELECT e.attempt_id FROM work_delivery_effect e JOIN work_item i ON i.id=e.work_item_id
                    WHERE e.state NOT IN ('delivered','refused') AND i.workflow_status <> 'stopped' AND (e.not_before IS NULL OR e.not_before<=now())
                    ORDER BY e.created_at LIMIT 20
                ), observations AS (
                    UPDATE work_delivery_effect SET observed_at=now() WHERE attempt_id IN (
                        SELECT e.attempt_id FROM work_delivery_effect e JOIN work_item i ON i.id=e.work_item_id
                        WHERE e.state IN ('publishing','proposing','pushed') AND i.workflow_status='stopped'
                        ORDER BY e.observed_at NULLS FIRST,e.created_at LIMIT 20
                    ) RETURNING attempt_id
                )
                SELECT attempt_id FROM active UNION ALL SELECT attempt_id FROM observations
                """);ResultSet rs=ps.executeQuery()) {
            while(rs.next())ids.add(rs.getObject(1,UUID.class));
>>>>>>> spire-base-1ad91fa325205032d9e85ecd309ca5178145bf23
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        for(UUID id:ids) { cursor = id; advance(id); }
    }

    public void claimed(dev.codespire.contract.event.RunPublicationClaimed notice) {
        try (var c = dataSource.getConnection(); var ps = c.prepareStatement("""
                UPDATE work_delivery_effect SET reason='publication_claimed'
                 WHERE attempt_id=? AND run_id=? AND state='publishing' AND permit IS NOT NULL
                """)) {
            ps.setObject(1, notice.deliveryAttemptId());
            ps.setString(2, notice.runId());
            ps.executeUpdate();
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    public void parked(RunPublicationParked notice) {
        new ParkedDelivery(this, transitions).parked(notice);
    }

    RunCommand.PublishWorkRun storedCommand(Connection c, UUID attempt) throws SQLException, java.io.IOException {
        try (var ps = c.prepareStatement("SELECT permit FROM work_delivery_effect WHERE attempt_id=?")) {
            ps.setObject(1, attempt);
            try (var rows = ps.executeQuery()) {
                if (!rows.next() || rows.getBytes(1) == null) return null;
                return mapper.readValue(encryption.decrypt(rows.getBytes(1),
                        "work-delivery-permit:" + attempt), RunCommand.PublishWorkRun.class);
            }
        }
    }

    private RunCommand.PublishWorkRun unclaimed(Connection c, UUID attempt) throws SQLException, java.io.IOException {
        try (var ps = c.prepareStatement("""
                SELECT permit FROM work_delivery_effect WHERE attempt_id=? AND state='publishing'
                  AND reason IS DISTINCT FROM 'publication_claimed'
                """)) {
            ps.setObject(1, attempt);
            try (var rows = ps.executeQuery()) {
                if (!rows.next()) return null;
                return mapper.readValue(encryption.decrypt(rows.getBytes(1),
                        "work-delivery-permit:" + attempt), RunCommand.PublishWorkRun.class);
            }
        }
    }
    public void advance(UUID id) {
        Effect effect=read(id);if(effect==null || Set.of("delivered","refused").contains(effect.state()))return;
        if("publishing".equals(effect.state())) {
            var run=runs.find(effect.run()).orElseThrow();
            if ("stopped".equals(store.load(effect.item()).workflowStatus())) {
                // The permit may already have reached the worker. Only observe its terminal report.
                if (run.endedAt() != null) {
                    boolean pushed = "succeeded".equals(run.status()) && Objects.equals("refs/heads/"+run.branch(), run.pushedRef());
                    state(effect, "refused", pushed ? "push_observed_after_stop" : "publication_failed");
                }
                // Expiry prevents a new push but cannot disprove one already in progress.
                return;
            }
            if(run.endedAt()!=null) {
                if(!"succeeded".equals(run.status()) || !Objects.equals("refs/heads/"+run.branch(),run.pushedRef())) {stop(effect,"publication_failed");return;}
                if(!state(effect,"pushed",null))return;effect=read(id);
            } else if(!clock.now().isBefore(effect.expires())) {
                // A write can have landed before expiry. Keep its claim until the worker reconciles it.
                if (WorkReviewFixFailure.current(store.load(effect.item()), effect)
                        && WorkReviewFixLifecycle.inProgress(WorkItemTransitions.facts(store.history(effect.item())))) {
                    // The worker can close only the exact unclaimed predecessor under the claim lock.
                    try (var c = dataSource.getConnection()) {
                        var command = unclaimed(c, id);
                        if (command != null && command.permit().reviewFix()) transport.publish(command);
                    } catch (SQLException | java.io.IOException failure) {
                        throw new IllegalStateException("Cannot request publication reconciliation", failure);
                    }
                    return;
                }
                if(stopExpired(effect))cancelRefused(effect);
                return;
            } else {
                // A permit is a short lease, not permanent authority. Cancel when a later
                // observation invalidates it; an already executing push may still win that race.
                Effect waiting=effect;
                var authority=transitions.observe(store.load(effect.item()));
                Claim retry = QuarkusTransaction.requiringNew().call(()->claim(waiting,authority));
                if (retry != null && retry.permit() != null) {
                    // A broker ack does not prove acceptance. Redelivery contends for the same durable claim.
                    transport.publish(retry.permit());
                }
                cancelRefused(effect);
                return;
            }
        }
        WorkItemEvent item=store.load(effect.item());
        // Before the evidence is read from the forge: a host or a store may be away for hours, and each pass would read it again.
        // Only while the item waits for this delivery: one that ended is refused below, whatever they say.
        if("pending".equals(effect.state()) && "active".equals(item.workflowStatus()) && id.equals(item.progress().attemptId())
                && readiness.mustWait(id,effect.run()))return;
        if ("stopped".equals(item.workflowStatus()) && "pushed".equals(effect.state())) {
            state(effect, "refused", "push_observed_after_stop");
            return;
        }
        if("proposing".equals(effect.state()) && HELD.contains(item.workflowStatus())) {
            held.observe(effect,item,runs);return;
        }
        if("proposing".equals(effect.state()) && item.progress().execution()!=null
                && item.progress().execution().pullRequest()!=null && item.progress().execution().runId().equals(effect.run())
                && completedDelivery(effect)) {
            state(effect,"delivered",null);return;
        }
        var observed=transitions.observe(item);Effect before=effect;
        Claim claim=QuarkusTransaction.requiringNew().call(()->claim(before,observed));
        if(claim==null)return;
        if(claim.permit()!=null) {
            var send = new WorkDispatch.Coordinates(WorkDispatch.Kind.PUSH, before.item(), before.generation(), before.attempt(), claim.token());
            if (!sends.authorize(send)) return;
            RunLaunch.Outcome sent=transport.publish(claim.permit());
<<<<<<< HEAD
            if (claim.permit().permit().reviewFix()) return;
            if(sent instanceof RunLaunch.DefiniteMiss)state(before,"pending","publication_dispatch_missed");
=======
            if(sent instanceof RunLaunch.DefiniteMiss)sends.missed(send);
>>>>>>> spire-base-1ad91fa325205032d9e85ecd309ca5178145bf23
            else if(sent instanceof RunLaunch.Uncertain)state(before,"publishing","publication_dispatch_uncertain");
            return;
        }
        if(claim.kept()!=null) {
            // A land fix pushed to its own pull request's branch; the pull request is reused, never opened again (§7.5).
            WorkItemEvent current=store.load(before.item());
            WorkItemTransitions.Outcome complete=transitions.complete(before.item(),new WorkItemTransitions.PhaseResult(before.attempt(),true,0,0,0,true,
                    current.progress().execution().delivered(claim.kept())));
            if(complete.status()==200)state(before,"delivered",null);
            return;
        }
        if ("pushed".equals(before.state())
                && !sends.authorize(new WorkDispatch.Coordinates(WorkDispatch.Kind.PROPOSE, before.item(), before.generation(), before.attempt(), claim.token()))) return;
        try {
            PullRequestRef opened="proposing".equals(before.state())
                    ?claim.sink().findByHead(observed.source().repository(),claim.request().headBranch(),claim.request().baseBranch()).orElse(null)
                    :claim.sink().open(observed.source().repository(),claim.request());
            if(opened==null){state(before,"proposing","proposal_outcome_unknown");return;}
            if (HELD.contains(store.load(before.item()).workflowStatus())) {
                runs.pullRequestOpened(before.run(),opened.number(),opened.url());
                held.linkAndObserve(before, opened);
                return;
            }
            if(!Objects.equals(claim.request().draft(),opened.draft())) {stop(before,"requested_pr_state_not_observed");return;}
            runs.pullRequestOpened(before.run(),opened.number(),opened.url());
            var current=store.load(before.item());
            var complete=transitions.complete(before.item(),new WorkItemTransitions.PhaseResult(before.attempt(),true,0,0,0,true,
                    current.progress().execution().delivered(opened)));
            if(complete.status()==200)state(before,"delivered",null);
            else if(HELD.contains(store.load(before.item()).workflowStatus()))held.linkAndObserve(before, opened);
        }catch(PullRequestSink.DeliveryUnavailable refusal) {
            stop(before,refusal.getMessage());
        }catch(RuntimeException failure) {
            // Never POST again after an ambiguous response. Recovery reads the forge by both branches.
            state(before,"proposing","proposal_outcome_unknown");
        }
    }
<<<<<<< HEAD

    /** The sweep may have read publishing just before the worker parked it. A CancelRun would discard the build. */
    private void cancelRefused(Effect effect) {
        boolean cancel;
        try (Connection c = dataSource.getConnection(); var ps = c.prepareStatement("""
                SELECT 1 FROM work_delivery_effect WHERE attempt_id=? AND state='refused' AND parked_fix_id IS NULL
                """)) {
            ps.setObject(1, effect.attempt());
            try (var rows = ps.executeQuery()) { cancel = rows.next(); }
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
        if (cancel) transport.cancel(effect.run());
    }

    private void observeHeldProposal(Effect effect,WorkItemEvent item) {
        try {
            byte[] stored=encryption.decrypt(effect.request(),"work-delivery-request:"+effect.attempt());
            PullRequestRef pr;
            // A land fix's row holds the pull request its push updated; a row is proposing only after that push, so there
            // is nothing left to find. A proposal's row holds the request it sent.
            if(!mapper.readTree(stored).has("headBranch"))pr=mapper.readValue(stored,PullRequestRef.class);
            else {
                var account=accounts.resolve(item.repositoryId()).orElseThrow();
                var source=sources.get(item.sourceId()).orElseThrow();
                var request=mapper.readValue(stored,PullRequestSink.NewPullRequest.class);
                // The write was already claimed before takeover. Recovery may only read its outcome.
                var found=clients.pullRequestSink(account).findByHead(source.repository(),request.headBranch(),request.baseBranch());
                if(found.isEmpty())return;
                pr=found.orElseThrow();runs.pullRequestOpened(effect.run(),pr.number(),pr.url());
            }
            QuarkusTransaction.requiringNew().run(()->{
                try(var c=dataSource.getConnection()) {
                    sources.get(c,item.sourceId(),true);policies.get(c,item.repositoryId(),true);WorkItemTransitions.lockItem(c,item.workItemId());
                    var claimed=lockDelivery(c,effect);
                    if(claimed==null || !"proposing".equals(claimed.state()))return;
                    var history=store.history(item.workItemId());var current=(WorkItemEvent)history.getLast().payload();
                    if(!Set.of("suspended","retired").contains(current.workflowStatus()))return;
                    var execution=current.progress().execution();
                    if(execution!=null && effect.run().equals(execution.runId()))
                        store.appendDecision(c,history,WorkItemLifecycle.state(current,current.workflowStatus(),current.reason(),"PUBLICATION_OBSERVED",
                                current.gate(),current.progress().withExecution(execution.delivered(pr))),"held-proposal:"+effect.attempt());
                    state(effect,"delivered","publication_observed_after_takeover");
                }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
                catch(java.io.IOException failure){throw new IllegalStateException("Cannot record publication outcome",failure);}
            });
        }catch(RuntimeException | java.io.IOException unavailable) { /* Preserve the proposing row; the next sweep only re-reads. */ }
    }

    /** Called in the same transaction as consumption. The sweep dispatches only after commit. */
    record Retry(WorkItemEvent next, WorkPublicationPermit spent, WorkItemTransitions.Observation observed) {}

    void issueRetry(Connection c, Retry retry) throws SQLException {
        var next = retry.next();
        var spent = retry.spent();
        var observed = retry.observed();
        var effect = read(c, next.progress().attemptId(), true);
        if (effect == null || !"pending".equals(effect.state())) throw new SQLException("Missing repair delivery");
        var issued = claim(effect, observed, spent.deliveryAttemptId());
        if (issued == null || issued.permit() == null) throw new SQLException("Cannot issue the repair permit");
        var fresh = issued.permit().permit();
        if (!spent.expectedRemoteHead().equals(fresh.expectedRemoteHead())
                || !Objects.equals(spent.mergedBaseTip(), fresh.mergedBaseTip()))
            throw new SQLException("Repair lease or base changed");
    }

=======
>>>>>>> spire-base-1ad91fa325205032d9e85ecd309ca5178145bf23
    private Claim claim(Effect expected,WorkItemTransitions.Observation observed) {
        return claim(expected, observed, null);
    }

    private Claim claim(Effect expected,WorkItemTransitions.Observation observed,UUID parked) {
        try(Connection c=dataSource.getConnection()) {
            if(!transitions.current(c,observed))return null;
            WorkItemTransitions.lockItem(c,expected.item());
            Effect effect=lockDelivery(c,expected);if(effect==null || !effect.state().equals(expected.state()))return null;
            var history=store.history(effect.item());var item=(WorkItemEvent)history.getLast().payload();
            if (HELD.contains(item.workflowStatus()) && Set.of("publishing", "proposing").contains(effect.state())) return null;
            String refusal=refusal(c,item,effect,history,observed);
            if(refusal!=null){stopLocked(c,history,item,effect,refusal);return null;}
            // Lock the factory identity separately: the tracker source may use a different account.
            try(PreparedStatement ps=c.prepareStatement("SELECT p.id FROM repository_account a JOIN scm_provider p ON p.id=a.account_id WHERE a.repository_id=? AND a.role='FACTORY' FOR UPDATE OF p")) {
                ps.setObject(1,item.repositoryId());try(ResultSet rs=ps.executeQuery()){if(!rs.next()){stopLocked(c,history,item,effect,"factory_account_unavailable");return null;}}
            }
            var account=accounts.resolve(item.repositoryId()).orElse(null);
            // Read under the item lock, like the run dispatcher's: a land fix pushes with the lease on the approved head.
            WorkLandFixes.Fix fix=landFixes.current(c,history).orElse(null);
            if(account==null){stopLocked(c,history,item,effect,"factory_account_unavailable");return null;}
            if ("publishing".equals(effect.state()) && WorkReviewFixLifecycle.inProgress(WorkItemTransitions.facts(history))) {
                var command = unclaimed(c, effect.attempt());
                return command != null && command.permit().reviewFix() && command.permit().validAt(clock.now())
                        ? new Claim(permits.forDispatch(c, command), null, null) : null;
            }
            PullRequestSink sink=clients.pullRequestSink(account);
            var run=runs.find(effect.run()).orElseThrow();
            if("pending".equals(effect.state()) && !"awaiting_delivery".equals(run.status())) {
                stopLocked(c,history,item,effect,"held_run_not_ready");return null;
            }
            // A land fix opens no pull request: its run's base is the item branch itself, which no forge takes as a base.
            PullRequestSink.NewPullRequest request=fix!=null?null:new PullRequestSink.NewPullRequest(run.branch(),run.baseBranch(),"Prepared work: "+item.issue().issueKey(),
                    "Prepared work item: "+item.issue().link()+"\n\nBuilt commit: `"+item.progress().execution().head()+"`"
                            +WorkPullRequestSteps.section(item, observed.artifacts(), summaries.list(c, item.workItemId(), item.generation()))
                            +WorkPullRequestUnverified.section(item.steps(),item.progress().execution(),operators::named) + "\n\n<!-- spire-delivery:" + effect.attempt() + " -->",
                    "draft_pr".equals(item.policy().effective().get(WorkPolicy.Phase.DELIVER)));
            if(request!=null && request.draft() && !sink.supportsDrafts()){stopLocked(c,history,item,effect,"draft_pr_unsupported");return null;}
            if("pending".equals(effect.state())) {
<<<<<<< HEAD
                // A returned permit can be issued again for this delivery. Keep the spent predecessor.
                if (parked == null && WorkReviewFixLifecycle.PUSH_AGAIN.equals(item.reason())) {
                    var returned = storedCommand(c, effect.attempt());
                    if (returned == null || returned.permit().parkedAttemptId() == null) return null;
                    parked = returned.permit().parkedAttemptId();
                }
                return new Claim(permits.claim(c,new WorkDeliveryPermits.Wanted(effect,item,account,fix,
                        WorkReviewFixLifecycle.inProgress(WorkItemTransitions.facts(history)),parked)),null,null);
=======
                UUID token = UUID.randomUUID();
                return new Claim(permits.claim(c,new WorkDeliveryPermits.Wanted(effect,item,account,fix),token),null,null,null,token);
>>>>>>> spire-base-1ad91fa325205032d9e85ecd309ca5178145bf23
            }
            UUID token = null;
            if("proposing".equals(effect.state())) {
                // A land fix's row holds the pull request its push updated: completing delivery on it is all that is left.
                if(fix==null)request=mapper.readValue(encryption.decrypt(effect.request(),"work-delivery-request:"+effect.attempt()),PullRequestSink.NewPullRequest.class);
            }
            else if("pushed".equals(effect.state())) {
                if (fix == null) token = UUID.randomUUID();
                try(PreparedStatement ps=c.prepareStatement("UPDATE work_delivery_effect SET state='proposing',request=?,send_claim=?,reason=CASE WHEN ? THEN 'awaiting_send' END WHERE attempt_id=?")) {
                    // A proposing row must hold its request (V70); a land fix holds the pull request it updates instead.
                    ps.setBytes(1,encode(request==null?fix.pullRequest():request,"work-delivery-request:"+effect.attempt()));
                    ps.setObject(2,token);ps.setBoolean(3,fix==null);ps.setObject(4,effect.attempt());ps.executeUpdate();
                }
            } else return null;
            return new Claim(null,sink,request,fix==null?null:fix.pullRequest(),token);
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        catch(java.io.IOException failure){throw new IllegalStateException("Cannot persist work delivery",failure);}
    }
    private String refusal(Connection c,WorkItemEvent item,Effect effect,List<dev.codespire.contract.event.EventEnvelope> history,
                           WorkItemTransitions.Observation observed) throws SQLException {
        if(item.generation()!=effect.generation() || !Objects.equals(item.progress().attemptId(),effect.attempt())
                || !"deliver".equals(item.phase()) || !"active".equals(item.workflowStatus()))return "work_item_changed";
        if(observed.evidence().failure()!=null)return observed.evidence().failure();
        if(observed.artifacts().failure()!=null)return observed.artifacts().failure();
        var admitted=history.stream().map(event->(WorkItemEvent)event.payload())
                .filter(event->"PHASE_STARTED".equals(event.milestone()) && effect.attempt().equals(event.progress().attemptId())).findFirst().orElseThrow();
        if(!transitions.select(observed,item).equals(admitted.policy()) || observed.policy().revision()!=admitted.policyRevision())return "policy_changed_before_delivery";
        WorkExecution execution=item.progress().execution();
        if(execution==null || !execution.deliverable() || !execution.runId().equals(effect.run()) || item.preparation()==null
                || !execution.build().preparationBinding().equals(item.preparation().binding()))return "verified_build_required";
        try(PreparedStatement ps=c.prepareStatement("""
                SELECT 1 FROM work_run_effect b JOIN factory_run r ON r.run_id=b.run_id
                JOIN work_phase_attempt v ON v.work_item_id=b.work_item_id AND v.generation=b.generation
                WHERE b.run_id=? AND b.work_item_id=? AND b.generation=? AND b.attempt_id=? AND b.preparation_binding=?
                  AND b.ready_processed AND r.checkpoint_head=? AND v.id=? AND v.phase='verify' AND v.state='completed'
                """)) {
            ps.setString(1,effect.run());ps.setString(2,item.workItemId());ps.setLong(3,item.generation());ps.setObject(4,execution.build().buildAttemptId());
            ps.setString(5,execution.build().preparationBinding());ps.setString(6,execution.head());ps.setObject(7,execution.verificationAttempt());
            try(ResultSet rs=ps.executeQuery()){if(!rs.next())return "verified_checkpoint_not_observed";}
        }
        String mode=item.policy().effective().get(WorkPolicy.Phase.DELIVER);
        return Set.of("pr","draft_pr").contains(mode)?null:"deliver_off";
    }
    private byte[] encode(Object value,String aad) throws java.io.IOException {return encryption.encrypt(mapper.writeValueAsBytes(value),aad);}
    private boolean completedDelivery(Effect effect) {
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("SELECT 1 FROM work_phase_attempt WHERE id=? AND work_item_id=? AND generation=? AND phase='deliver' AND state='completed'")) {
            ps.setObject(1,effect.attempt());ps.setString(2,effect.item());ps.setLong(3,effect.generation());
            try(ResultSet rs=ps.executeQuery()){return rs.next();}
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
    }
    // Takeover writes the item before the delivery. The aggregate advisory lock alone
    // does not serialize the row lock taken by the deferred activity trigger.
    static void lockItemRow(Connection c,String item) throws SQLException {
        try(var ps=c.prepareStatement("SELECT id FROM work_item WHERE id=? FOR NO KEY UPDATE")) {
            ps.setString(1,item);
            try(var rows=ps.executeQuery()) {
                if(!rows.next())throw new SQLException("Delivery work item missing");
            }
        }
    }
    Effect lockDelivery(Connection c,Effect effect) throws SQLException {
        lockItemRow(c,effect.item());
        return read(c,effect.attempt(),true);
    }
<<<<<<< HEAD
    Effect read(UUID id) {try(Connection c=dataSource.getConnection()){return read(c,id,false);}catch(SQLException failure){throw WorkSourceRegistry.database(failure);}}
    Effect read(Connection c,UUID id,boolean lock) throws SQLException {
=======
    private Effect read(UUID id) {try(Connection c=dataSource.getConnection()){return read(c,id,false);}catch(SQLException failure){throw WorkSourceRegistry.database(failure);}}
    static Effect read(Connection c,UUID id,boolean lock) throws SQLException {
>>>>>>> spire-base-1ad91fa325205032d9e85ecd309ca5178145bf23
        String sql=lock?"SELECT * FROM work_delivery_effect WHERE attempt_id=? FOR UPDATE":"SELECT * FROM work_delivery_effect WHERE attempt_id=?";
        try(PreparedStatement ps=c.prepareStatement(sql)){ps.setObject(1,id);try(ResultSet rs=ps.executeQuery()){
            if(!rs.next())return null;Timestamp expires=rs.getTimestamp("permit_expires_at");
            return new Effect(id,rs.getString("work_item_id"),rs.getLong("generation"),rs.getString("run_id"),rs.getString("state"),expires==null?null:expires.toInstant(),rs.getBytes("request"));
        }}
    }
    boolean state(Effect effect,String state,String reason) {
        String expected=switch(state) {
            case "pushed","publishing" -> "publishing";
            case "proposing","delivered" -> "proposing";
            default -> effect.state();
        };
        // A stale observation must not rewind another caller's durable proposal claim.
        return QuarkusTransaction.joiningExisting().call(()->{
            try(Connection c=dataSource.getConnection()) {
                lockItemRow(c,effect.item());
                try(var ps=c.prepareStatement("""
                        UPDATE work_delivery_effect SET state=?,reason=? WHERE attempt_id=?
                        AND state=?
                        """)) {
                    ps.setString(1,state);ps.setString(2,reason);ps.setObject(3,effect.attempt());
                    ps.setString(4,expected);
                    return ps.executeUpdate()==1;
                }
            }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        });
    }
    private void stop(Effect effect,String reason) {stopWhile(effect,reason,held->true);}
    /** Only while the row waits for this permit: a run worker without an answer from its store may have given it back. */
    private boolean stopExpired(Effect effect) {return stopWhile(effect,"publication_permit_expired",held->"publishing".equals(held.state()) && effect.expires().equals(held.expires()));}
    private boolean stopWhile(Effect effect,String reason,java.util.function.Predicate<Effect> isStill) {
        return QuarkusTransaction.requiringNew().call(()-> {
            try(Connection c=dataSource.getConnection()) {
                var reference=store.load(effect.item());
                var source=sources.get(c,reference.sourceId(),true).orElseThrow();policies.get(c,source.repositoryId(),true);
                WorkItemTransitions.lockItem(c,effect.item());var history=store.history(effect.item());var item=(WorkItemEvent)history.getLast().payload();
                if(!isStill.test(lockDelivery(c,effect)))return false;
                if ("publication_permit_expired".equals(reason) && WorkItemStop.byOperator(item)) return false;
                stopLocked(c,history,item,effect,reason);return true;
            }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
            catch(java.io.IOException failure){throw new IllegalStateException("Cannot record delivery refusal",failure);}
        });
    }
<<<<<<< HEAD
    void stopLocked(Connection c,List<dev.codespire.contract.event.EventEnvelope> history,WorkItemEvent item,Effect effect,String reason) throws SQLException,java.io.IOException {
        if (!state(effect, "refused", reason) || !WorkReviewFixFailure.current(item, effect)) return;
        WorkReviewFixFailure.Refusal refusal = new WorkReviewFixFailure.Refusal(history, effect, reason);
        WorkItemEvent next = WorkReviewFixFailure.delivery(c, refusal, runs);
        transitions.decide(c, new WorkItemTransitions.Decision(history, next, "delivery-refused:" + effect.attempt()));
=======
    private void stopLocked(Connection c,List<dev.codespire.contract.event.EventEnvelope> history,WorkItemEvent item,Effect effect,String reason) throws SQLException,java.io.IOException {
        Effect current = read(c, effect.attempt(), true);
        if (current == null || Set.of("delivered", "refused").contains(current.state())) return;
        if ("publication_permit_expired".equals(reason)
                && (WorkItemStop.byOperator(item) || !"publishing".equals(current.state()))) return;
        if (!state(current, "refused", reason)) return;
        // Only a deliver still running is stopped by its row. A merge, a close or a takeover already ended it, and a
        // refusal written over them would hide that; a land fix's pull request can be merged before its delivery completes.
        if(item.generation()==effect.generation() && Objects.equals(item.progress().attemptId(),effect.attempt())
                && "deliver".equals(item.phase()) && "active".equals(item.workflowStatus()))
            transitions.decide(c,new WorkItemTransitions.Decision(history,WorkItemLifecycle.state(item,"stopped",reason,"WORK_ITEM_REFUSED",item.gate(),item.progress().reserve(false)),"delivery-refused:"+effect.attempt()));
>>>>>>> spire-base-1ad91fa325205032d9e85ecd309ca5178145bf23
    }
}
