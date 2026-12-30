package dev.codespire.orchestrator.work;

import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.orchestrator.work.WorkReviewCheckRepairs.Skip;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.readmodel.ReviewFixFindings;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import dev.codespire.orchestrator.repository.BlockingRule;
import dev.codespire.orchestrator.review.checks.ChecksReader;
import dev.codespire.orchestrator.review.checks.ChecksVerdict;
import dev.codespire.orchestrator.review.checks.ChecksWait;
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
    /** The factory's request for the reviewer bot (ADR-047 D9). */
    @Inject WorkReviewerRequests requests;
    @Inject WorkContinuedReview continued;
    /** The factory's own fix of a blocking review when Review mode is auto (artyomsv/code-spire#623). */
    @Inject WorkReviewFixes reviewFixes;
    @Inject dev.codespire.orchestrator.readmodel.ReviewFixFindings fixFindings;
    @Inject WorkReviewFixRows fixRows;
    @Inject ReviewRoundLock rounds;
    @Inject ReviewLifecycleService lifecycle;
    @Inject WorkReviewStatusReader statuses;
    /** A review skipped for failed checks, or waiting on a conflict: repaired beside this sweep, never in it. */
    @Inject WorkReviewCheckRepairs checkRepairs;
    @Inject WorkReviewCheckQueue checkQueue;
    @Inject ChecksReader checks;
    private static final org.jboss.logging.Logger LOG=org.jboss.logging.Logger.getLogger(WorkReview.class);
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
        for (String id : ids) enqueue(id);
    }

    void enqueue(String id) {
        observe(id).ifPresent(skip -> {
            if (skip.posted() == null) checkQueue.offer(skip);
            else checkQueue.offer(skip, () -> check(skip));
        });
    }
    /** One item's whole step, a check repair included. The sweep gives that part to {@link WorkReviewCheckQueue}. */
    public void advance(String id) {
        observe(id).ifPresent(this::check);
    }
    /** @return the skip a check repair must answer; empty when the item's review was handled here */
    private Optional<Skip> observe(String id) {
        var item=store.load(id);if(item==null || !"review".equals(item.phase()) || !"active".equals(item.workflowStatus()))return Optional.empty();
        WorkExecution execution=item.progress().execution();
        if(execution==null || execution.pullRequest()==null){waiting(item,"delivered_pr_required");return Optional.empty();}
        if(Boolean.TRUE.equals(execution.pullRequest().draft()) && !ensureMarkedReady(item,execution))return Optional.empty();
        int minimum = 0;
        if (continued.applies(item)) {
            minimum = continued.round(item);
            if (minimum == 0) { waiting(item, "review_request_pending"); return Optional.empty(); }
        } else requests.ensure(item,0,()->sameAttempt(item,store.load(id))); // marking it ready asked the forge
        Skip skip=new Skip(item,statuses.now(item, minimum));
        if(checkRepairs.repairable(skip))return Optional.of(skip);
        String reason=skip.observed().reason();
        // A person's /fix the loop waited for has pushed: hand over, since nothing re-reviews the head the item holds.
        if("review_head_not_observed".equals(reason) && WorkReviewFixes.waitedForManualFix(WorkItemTransitions.facts(store.history(id)),item)
                && !fixRows.manualFixLiveNow(skip.observed().review()))reviewFixes.manualFixPushed(item,skip.observed().review());
        else if(reason!=null)waiting(item,waitReason(item,skip.observed()));
        else {
            Posted posted = result(item, skip.observed()).orElse(null);
            if (posted == null) waiting(item, "review_result_pending");
            else if (posted.clear() && statusPush(item)) return Optional.of(new Skip(item, skip.observed(), posted));
            else finish(skip, posted);
        }
        return Optional.empty();
    }
    /** While no review of this head is known, a refused request for the reviewer is what the operator can act on. */
    private String waitReason(WorkItemEvent item,WorkReviewStatusReader.Observation observed) {
        boolean known=observed.review()!=null && !"review_head_not_observed".equals(observed.reason());
        return known?observed.reason():requests.refusal(item).orElse(observed.reason());
    }
    /** The sweep delegates live reads to the check queue. */
    private void check(Skip skip) {
        if (skip.posted() == null) {
            checkRepairs.repair(skip);
            return;
        }
        WorkItemEvent item = skip.item();
        ChecksVerdict verdict = checks.read(ChecksWait.admitted(skip.run(), item.repositoryId()));
        if (!verdict.pullRequestOpen()) return;
        if (verdict.lasting() || verdict.kind() == ChecksVerdict.Kind.RED
                || (verdict.kind() == ChecksVerdict.Kind.PENDING && verdict.conflicting())) {
            checkRepairs.repair(skip, verdict);
        } else if (verdict.kind() == ChecksVerdict.Kind.PENDING || verdict.kind() == ChecksVerdict.Kind.UNREADABLE) {
            waiting(item, "review_waiting_for_checks");
        } else {
            finish(skip, skip.posted());
        }
    }

    private void finish(Skip skip, Posted posted) {
        WorkItemEvent item = skip.item();
        WorkReviewStatusReader.Observation observed = skip.observed();
        if ((skip.posted() != null || fixRows.anyFixing(item.workItemId(), item.generation()))
                && !roundEnded(skip, posted)) return;
        if (!posted.clear()) { blocked(item, observed, posted.rule()); return; }
        // Review spend already belongs to the existing reviewer ledger. Merely observing it is not another call.
        transitions.complete(item.workItemId(),new WorkItemTransitions.PhaseResult(item.progress().attemptId(),true,0,0,0,true,
                item.progress().execution().reviewed(observed.review())));
    }
    /** A restart can fall between recording the push's review and completing the phase. Include done rows. */
    private boolean statusPush(WorkItemEvent item) {
        if (item.progress().repairs() == 0) return false;
        List<WorkItemEvent> facts = WorkItemTransitions.facts(store.history(item.workItemId()));
        if (!WorkReviewFixLifecycle.inProgress(facts)) return false;
        WorkItemEvent request = WorkReviewFixLifecycle.request(facts);
        try (Connection c = dataSource.getConnection()) {
            WorkReviewFixRows.Stored batch = fixRows.stored(c, request.progress().attemptId(), false);
            if (batch == null) throw new IllegalStateException("Missing review fix " + request.progress().attemptId());
            return batch.base() != null && batch.targets().stream()
                    .anyMatch(target -> WorkReviewFixPrompt.isStatus(target) && WorkReviewFixPrompt.hasEvidence(target));
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }

    /** The whole result that the observed run posted on the item's head; empty when it is not one. */
    Optional<Posted> result(WorkItemEvent item,WorkReviewStatusReader.Observation observed) {
        WorkExecution execution=item.progress().execution();
        var detail=reviews.loadDetail(observed.workspace(),observed.slug(),execution.pullRequest().number()).orElse(null);
        if(detail==null || !detail.id().equals(observed.review()) || !detail.sha().equals(execution.head())
                || !"completed".equals(detail.status()) || detail.degraded())return Optional.empty();
        BlockingRule rule=statuses.ruleOf(item,detail.id());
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
    private boolean roundEnded(Skip skip, Posted posted) {
        WorkItemEvent item = skip.item();
        WorkReviewStatusReader.Observation observed = skip.observed();
        WorkItemTransitions.Outcome result=rounds.holding(observed.review(),()->transitions.underLock(item.workItemId(),(c,history,current)->{
            if(!sameAttempt(item,current) || !observed.equals(statuses.locked(c,current)))return null;
            // A re-run can already be admitted while its header is still being projected.
            ReviewState state = lifecycle.currentState(observed.review());
            if (state.round() > observed.round()) return null;
            if (skip.posted() != null && !skip.completed(state)) return null;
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
