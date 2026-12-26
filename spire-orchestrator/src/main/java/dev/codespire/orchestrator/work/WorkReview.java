package dev.codespire.orchestrator.work;

import dev.codespire.secrets.WithoutText;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.pipeline.ReviewRerunService.FetchTarget;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.ReviewFixFindings;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.repository.BlockingRule;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import io.quarkus.narayana.jta.QuarkusTransaction;
import io.quarkus.scheduler.Scheduled;
import jakarta.enterprise.context.ApplicationScoped;
import jakarta.inject.Inject;
import javax.sql.DataSource;
import java.sql.*;
import java.util.*;

/** Observe the existing reviewer at the delivered head. This does not supply a verifier or a merge capability. */
@ApplicationScoped
public class WorkReview {
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkLandTransitions landTransitions;
    @Inject WorkSourceRegistry sources;
    @Inject WorkPolicyRegistry policies;
    @Inject ReviewProjection reviews;
    @Inject dev.codespire.orchestrator.factory.MachineAccounts accounts;
    @Inject dev.codespire.orchestrator.provider.ProviderClients clients;
    /** The REVIEWER registration, for the login the factory asks the forge to request (ADR-047 D9). */
    @Inject dev.codespire.orchestrator.repository.RepositoryAccounts repositoryAccounts;
    /** The factory's own fix of a blocking review when Review mode is auto (artyomsv/code-spire#623). */
    @Inject WorkReviewFixes reviewFixes;
    @Inject dev.codespire.orchestrator.readmodel.ReviewFixFindings fixFindings;
    @Inject WorkReviewFixRows fixRows;
    @Inject ReviewRoundLock rounds;
    @Inject ReviewLifecycleService lifecycle;
    @Inject WorkReviewStatusReader statuses;
    @Inject dev.codespire.orchestrator.pipeline.ReviewRerunService reruns;
    /** A review skipped for failed checks, or waiting on a conflict: repaired beside this sweep, never in it. */
    @Inject WorkReviewCheckRepairs checkRepairs;
    @Inject WorkReviewCheckQueue checkQueue;
    private static final org.jboss.logging.Logger LOG=org.jboss.logging.Logger.getLogger(WorkReview.class);
    /** The receipt channel of the reviewer request; the delivery is {@code reviewer-request:<attemptId>:<pr>}. */
    static final String REQUEST_CHANNEL="factory";
    /** Pull requests this process has marked ready, so a pending review does not read the forge on every pass. */
    private final Set<String> markedReady=java.util.concurrent.ConcurrentHashMap.newKeySet();
    /**
     * When a definite refusal (a closed PR, an unsupported forge) was last met, per attempt. Asked again only
     * after {@link #REFUSAL_RETRY}: a closed draft was otherwise re-read and re-mutated on every 5-second pass,
     * spending the factory account's API quota (review of PR #184).
     */
    private final java.util.Map<String,java.time.Instant> refusedAt=new java.util.concurrent.ConcurrentHashMap<>();
    static final java.time.Duration REFUSAL_RETRY=java.time.Duration.ofMinutes(10);

    @Scheduled(every="${spire.work-delivery-interval:5s}",concurrentExecution=Scheduled.ConcurrentExecution.SKIP)
    public void drain() {
        List<String> ids=new ArrayList<>();
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("SELECT id FROM work_item WHERE phase='review' AND workflow_status='active' ORDER BY updated_at LIMIT 20");ResultSet rs=ps.executeQuery()) {
            while(rs.next())ids.add(rs.getString(1));
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        for(String id:ids)observe(id).ifPresent(checkQueue::offer);
    }
    /** One item's whole step, a check repair included. The sweep gives that part to {@link WorkReviewCheckQueue}. */
    public void advance(String id) {
        observe(id).ifPresent(checkRepairs::repair);
    }
    /** @return the skip a check repair must answer; empty when the item's review was handled here */
    private Optional<WorkReviewCheckRepairs.Skip> observe(String id) {
        var item=store.load(id);if(item==null || !"review".equals(item.phase()) || !"active".equals(item.workflowStatus()))return Optional.empty();
        WorkExecution execution=item.progress().execution();
        if(execution==null || execution.pullRequest()==null){waiting(item,"delivered_pr_required");return Optional.empty();}
        if(Boolean.TRUE.equals(execution.pullRequest().draft()) && !ensureMarkedReady(item,execution))return Optional.empty();
        int minimum = 0;
        if (item.control() != null && item.control().operator() != null && continued(item)) {
            minimum = freshReview(item, execution);
            if (minimum == 0) { waiting(item, "review_request_pending"); return Optional.empty(); }
        } else ensureReviewerRequested(item,execution,RequestKind.ORDINARY);
        var skip=new WorkReviewCheckRepairs.Skip(item,statuses.now(item, minimum));
        if(checkRepairs.repairable(skip))return Optional.of(skip);
        String reason=skip.observed().reason();
        // A person's /fix the loop waited for has pushed: hand over, since nothing re-reviews the head the item holds.
        if("review_head_not_observed".equals(reason) && WorkReviewFixes.waitedForManualFix(WorkItemTransitions.facts(store.history(id)),item)
                && !fixRows.manualFixLiveNow(skip.observed().review()))reviewFixes.manualFixPushed(item,skip.observed().review());
        else if(reason!=null)waiting(item,reason);
        else posted(item,skip.observed());
        return Optional.empty();
    }
    /** Only the first review attempt following Continue, including one started through a review approval gate. */
    private boolean continued(WorkItemEvent item) {
        for (var event : WorkItemTransitions.facts(store.history(item.workItemId())).reversed()) {
            if (event.generation() != item.generation() || !"review".equals(event.phase())) return false;
            if ("OPERATOR_RESUMED".equals(event.milestone())) return "resume_continue".equals(event.reason());
            if ("PHASE_STARTED".equals(event.milestone()) && !Objects.equals(event.progress().attemptId(), item.progress().attemptId()))
                return false;
        }
        return false;
    }

    private enum RequestKind { ORDINARY, CONTINUE }

    /** Admit before notifying the forge so an immediate webhook for this head cannot start a second round. */
    private int freshReview(WorkItemEvent item, WorkExecution execution) {
        dev.codespire.contract.scm.RepoRef repo = repositoryOf(item);
        long pr = execution.pullRequest().number();
        String review = dev.codespire.contract.event.ReviewIds.reviewId(repo, pr);
        String key = "resume-review:" + item.progress().attemptId();
        return rounds.holding(review, () -> {
            if (!sameAttempt(item, store.load(item.workItemId()))) return 0;
            try (Connection c = dataSource.getConnection()) {
                int round = requestedRound(c, item.workItemId(), key);
                if (round == 0) {
                    WorkReviewStatusReader.Observation before = statuses.now(item);
                    if (before.review() != null && (!review.equals(before.review()) || !before.open())) return 0;
                    // A first registration comes through the forge. Persist its floor before the request can arrive.
                    round = before.review() == null ? lifecycle.currentState(review).round() + 1
                            : reruns.resumeHolding(new FetchTarget(repo, pr, execution.head()), key);
                    if (round == 0) return 0;
                    WorkItemControl.receipt(c, item.workItemId(), REQUEST_CHANNEL, key, Integer.toString(round));
                }
                if (!sameAttempt(item, store.load(item.workItemId()))) return 0;
                // Retry a missing notification receipt on each pass. The round floor itself
                // prevents stale results, including while waiting for first registration.
                try {
                    ensureReviewerRequested(item, execution, RequestKind.CONTINUE);
                } catch (RuntimeException failure) {
                    LOG.warnf(WithoutText.of(failure), "Reviewer notification pending for %s", item.workItemId());
                }
                return round;
            } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
            catch (RuntimeException failure) {
                LOG.warnf(WithoutText.of(failure), "Fresh review pending for %s", item.workItemId());
                return 0;
            }
        });
    }

    private int requestedRound(Connection c, String id, String key) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT outcome FROM work_activity_receipt WHERE work_item_id=? AND channel=? AND delivery_id=?")) {
            ps.setString(1, id);
            ps.setString(2, REQUEST_CHANNEL);
            ps.setString(3, key);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Integer.parseInt(rs.getString(1)) : 0;
            }
        }
    }

    /** The reviewer posted a result on the delivered head: end the round it answers, then complete, fix or wait. */
    private void posted(WorkItemEvent item,WorkReviewStatusReader.Observation observed) {
        Posted posted=result(item,observed).orElse(null);
        if(posted==null){waiting(item,"review_result_pending");return;}
        if(fixRows.anyFixing(item.workItemId(),item.generation()) && !roundEnded(item,observed,posted))return;
        if(!posted.clear()){blocked(item,observed,posted.rule());return;}
        // Review spend already belongs to the existing reviewer ledger. Merely observing it is not another call.
        transitions.complete(item.workItemId(),new WorkItemTransitions.PhaseResult(item.progress().attemptId(),true,0,0,0,true,
                item.progress().execution().reviewed(observed.review())));
    }
    /** The whole result that the observed run posted on the item's head; empty when it is not one. */
    Optional<Posted> result(WorkItemEvent item,WorkReviewStatusReader.Observation observed) {
        WorkExecution execution=item.progress().execution();
        var detail=reviews.loadDetail(observed.workspace(),observed.slug(),execution.pullRequest().number()).orElse(null);
        if(detail==null || !detail.id().equals(observed.review()) || !detail.sha().equals(execution.head())
<<<<<<< HEAD
                || !"completed".equals(detail.status()) || detail.degraded()) {waiting(item,"review_result_pending");return;}
        BlockingRule rule=statuses.ruleOf(item,detail.id());
=======
                || !"completed".equals(detail.status()) || detail.degraded())return Optional.empty();
        BlockingRule rule=ruleOf(item,detail.id());
>>>>>>> spire-base-40dc438ea5e076ae65a95c69a0fa981df8add93f
        // One read of the review: what blocks and what is open come from the same result, the posted run observed above.
        var open=fixFindings.read(detail.id(),rule);
        return open.postedAt(execution.head(),observed.runToken())?Optional.of(new Posted(rule,open)):Optional.empty();
    }
    /** The findings of the posted review and the rule they were read under. */
    record Posted(BlockingRule rule,ReviewFixFindings.Snapshot open) {
        /** Whether nothing in the review blocks the pull request. */
        boolean clear() {return open.blocking().isEmpty();}
    }
    /** @return false when the review or the item changed since it was observed; the next pass looks again */
    private boolean roundEnded(WorkItemEvent item,WorkReviewStatusReader.Observation observed,Posted posted) {
        var result=rounds.holding(observed.review(),()->transitions.underLock(item.workItemId(),(c,history,current)->{
            if(!sameAttempt(item,current) || !observed.equals(statuses.locked(c,current)))return null;
            // A re-run can already be admitted while its header is still being projected.
            if(lifecycle.currentState(observed.review()).round()>observed.round())return null;
            if(!fixFindings.read(c,observed.review(),posted.rule()).equals(posted.open()))return null;
            reviewFixes.reviewed(c,WorkItemTransitions.facts(history),new WorkReviewFixes.PostedReview(observed.review(),posted.open()));
            return new WorkItemTransitions.Outcome(200,"review_observed",current);
        }));
        return result!=null;
    }
    private void blocked(WorkItemEvent item,WorkReviewStatusReader.Observation observed,BlockingRule rule) {
        // Review mode auto fixes the findings itself, after a land fix too (artyomsv/code-spire#623): what blocks starts a
        // batch, and the batch fixes every open finding, the blocking ones first. The loop ends when nothing blocks; the
        // repository's severity ladder lowers what blocks as rounds go on. A head fixed once already waits for a person.
        if(reviewAuto(item)) {
            WorkItemTransitions.Outcome fixed=reviewFixes.request(new WorkReviewFixes.Request(item,observed.review(),rule,observed.runToken()));
            if(WorkReviewFixes.MANUAL_FIX_RUNNING.equals(fixed.reason()))waiting(item,WorkReviewFixes.MANUAL_FIX_RUNNING);
            else if(Set.of("review_fix_already_made","review_fix_not_auto").contains(fixed.reason()))waiting(item,"review_blockers_open");
            return;
        }
        // A land fix the reviewer holds goes to the operator with the review; no agent fixes findings in this loop (§6).
        if(WorkItemLifecycle.landFixInProgress(WorkItemTransitions.facts(store.history(item.workItemId()))))
            landTransitions.landFixReviewBlocked(item.workItemId(),item.progress().attemptId());
        else waiting(item,"review_blockers_open");
    }
    static boolean sameAttempt(WorkItemEvent seen, WorkItemEvent item) {
        return "review".equals(item.phase()) && "active".equals(item.workflowStatus())
                && item.generation() == seen.generation() && item.sourceId().equals(seen.sourceId())
                && item.repositoryId().equals(seen.repositoryId()) && item.policyRevision() == seen.policyRevision()
                && item.policy().equals(seen.policy()) && item.progress().attemptId() != null
                && item.progress().attemptId().equals(seen.progress().attemptId())
                && seen.progress().execution().equals(item.progress().execution());
    }


    /** Whether the item's admitted profile reviews in {@code auto}: the only mode in which the factory fixes its findings. */
    static boolean reviewAuto(WorkItemEvent item) {
        return "auto".equals(item.policy().effective().get(WorkPolicy.Phase.REVIEW));
    }
    /**
     * Delivery is the end of the factory's work on a pull request, so a draft is marked ready for review
     * here. The reviewer skips drafts, and without this the review this phase waits for never comes
     * (item #41, 2026-10-08). Once per process: a pull request already ready is answered with no write, so
     * a restart costs one read.
     */
    private boolean ensureMarkedReady(WorkItemEvent item,WorkExecution execution) {
        String key=item.progress().attemptId()+":"+execution.pullRequest().number();
        if(markedReady.contains(key))return true;
        java.time.Instant refused=refusedAt.get(key);
        if(refused!=null && refused.plus(REFUSAL_RETRY).isAfter(java.time.Instant.now()))return false;
        var sink=accounts.resolve(item.repositoryId()).map(clients::pullRequestSink);
        if(sink.isEmpty()){waiting(item,"factory_account_unavailable");return false;}
        try {
            sink.orElseThrow().markReady(repositoryOf(item),execution.pullRequest());
            markedReady.add(key);
            refusedAt.remove(key);
            return true;
        }catch(dev.codespire.contract.port.PullRequestSink.DeliveryUnavailable refusal) {
            refusedAt.put(key,java.time.Instant.now());
            waiting(item,refusal.getMessage());return false;
        }catch(RuntimeException fault) {
            LOG.warnf("work item %s: pull request %d could not be marked ready (%s); the next pass tries again",
                    item.workItemId(),execution.pullRequest().number(),fault.getClass().getSimpleName());
            waiting(item,"ready_for_review_pending");return false;
        }
    }
    /**
     * D9: the reviewer bot is asked for the review once per attempt and pull request, with a receipt
     * (channel {@code factory}) so a restart does not ask twice; a refusal is a receipt, never a wait.
     * Skipped once the bot has posted for this head: a request then shows as "re-requested" noise.
     */
    private boolean ensureReviewerRequested(WorkItemEvent item,WorkExecution execution,RequestKind kind) {
        long pr=execution.pullRequest().number();String delivery="reviewer-request:"+item.progress().attemptId()+":"+pr;
        try(Connection c=dataSource.getConnection()) {
            if(WorkItemControl.received(c,item.workItemId(),REQUEST_CHANNEL,delivery) || kind == RequestKind.ORDINARY && reviewPostedForHead(c,item,execution))return true;
            String outcome=requestReviewer(item,execution);
            if(outcome!=null)WorkItemControl.receipt(c,item.workItemId(),REQUEST_CHANNEL,delivery,outcome);
            return outcome != null;
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
    }
    /** On row absence or a different head, not on observe()'s reason: that string is the same for no row and a degraded one. */
    private boolean reviewPostedForHead(Connection c,WorkItemEvent item,WorkExecution execution) throws SQLException {
        try(PreparedStatement ps=c.prepareStatement("SELECT commit_sha,status FROM review_status WHERE repository_id=? AND pr_id=?")) {
            ps.setObject(1,item.repositoryId());ps.setLong(2,execution.pullRequest().number());
            try(ResultSet rs=ps.executeQuery()) {
                return rs.next() && execution.head().equals(rs.getString("commit_sha")) && !WorkReviewStatusReader.UNDER_WAY.contains(rs.getString("status"));
            }
        }
    }
    /** @return the receipt outcome, or null on a fault: a fault is not an answer, so the next pass asks again (M-5) */
    private String requestReviewer(WorkItemEvent item,WorkExecution execution) {
        String login=repositoryAccounts.resolve(item.repositoryId(),dev.codespire.orchestrator.provider.ProviderRole.REVIEWER)
                .map(dev.codespire.orchestrator.provider.ScmProvider::botUsername).orElse("");
        if(login==null || login.isBlank())return "reviewer_login_unknown";
        var sink=accounts.resolve(item.repositoryId()).map(clients::pullRequestSink);
        if(sink.isEmpty())return "reviewer_request_refused:factory_account_unavailable";
        try{sink.orElseThrow().requestReviewers(repositoryOf(item),execution.pullRequest(),List.of(login));return "reviewer_requested";}
        catch(dev.codespire.contract.port.PullRequestSink.DeliveryUnavailable refusal) {
            LOG.warnf("work item %s: the forge refused to request reviewer %s on pull request %d (%s)",item.workItemId(),login,execution.pullRequest().number(),refusal.getMessage());
            return "reviewer_request_refused:"+refusal.getMessage();
        }catch(RuntimeException fault) {
            LOG.warnf(WithoutText.of(fault), "work item %s: requesting reviewer %s on pull request %d failed (%s); it is tried again on the next pass",item.workItemId(),login,execution.pullRequest().number(),fault.getClass().getSimpleName());
            return null;
        }
    }
    private dev.codespire.contract.scm.RepoRef repositoryOf(WorkItemEvent item) {
        try(Connection c=dataSource.getConnection()) {
            return sources.get(c,item.sourceId(),false).orElseThrow(()->new IllegalStateException("Work source "+item.sourceId()+" is missing")).repository();
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
    }
    private void waiting(WorkItemEvent expected,String reason) {
        QuarkusTransaction.requiringNew().run(()-> {
            try(Connection c=dataSource.getConnection()) {
                var source=sources.get(c,expected.sourceId(),true).orElseThrow();policies.get(c,source.repositoryId(),true);
                WorkItemTransitions.lockItem(c,expected.workItemId());var history=store.history(expected.workItemId());var item=(WorkItemEvent)history.getLast().payload();
                if(!"review".equals(item.phase()) || !"active".equals(item.workflowStatus()) || !Objects.equals(item.progress().attemptId(),expected.progress().attemptId()) || reason.equals(item.reason()))return;
                store.appendDecision(c,history,WorkItemLifecycle.state(item,"active",reason,"REVIEW_WAITING",item.gate(),item.progress()),"review-wait:"+UUID.randomUUID());
            }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
            catch(java.io.IOException failure){throw new IllegalStateException("Cannot record review wait",failure);}
        });
    }
}
