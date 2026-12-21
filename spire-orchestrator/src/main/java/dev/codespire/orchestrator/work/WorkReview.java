package dev.codespire.orchestrator.work;

import com.fasterxml.jackson.databind.ObjectMapper;
import dev.codespire.contract.event.ReviewIds;
import dev.codespire.contract.work.*;
import dev.codespire.contract.lifecycle.ReviewState;
import dev.codespire.orchestrator.lifecycle.ReviewLifecycleService;
import dev.codespire.orchestrator.review.checks.ChecksWaitStatus;
import dev.codespire.orchestrator.review.run.ReviewRoundLock;
import dev.codespire.encryption.EncryptionService;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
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
    /** A review on its way: received, running, or waiting for its head's checks (V121). */
    private static final Set<String> UNDER_WAY=Set.of("received","reviewing",dev.codespire.orchestrator.review.checks.ChecksWaitStatus.WAITING);
    @Inject DataSource dataSource;
    @Inject WorkItemStore store;
    @Inject WorkItemTransitions transitions;
    @Inject WorkLandTransitions landTransitions;
    @Inject WorkSourceRegistry sources;
    @Inject WorkPolicyRegistry policies;
    @Inject ReviewProjection reviews;
    @Inject EncryptionService encryption;
    @Inject ObjectMapper mapper;
    @Inject dev.codespire.orchestrator.factory.MachineAccounts accounts;
    @Inject dev.codespire.orchestrator.provider.ProviderClients clients;
    /** The REVIEWER registration, for the login the factory asks the forge to request (ADR-047 D9). */
    @Inject dev.codespire.orchestrator.repository.RepositoryAccounts repositoryAccounts;
    /** The repository's "Block approval at" (V115): the level the land gate counts open findings at. */
    @Inject dev.codespire.orchestrator.repository.RepositoryRegistry repositories;
    /** The posted reviews of a pull request: which step of the severity ladder the round is on (V134, V146). */
    @Inject dev.codespire.orchestrator.llm.ReviewRuns runs;
    /** The factory's own fix of a blocking review when Review mode is auto (artyomsv/code-spire#623). */
    @Inject WorkReviewFixes reviewFixes;
    @Inject dev.codespire.orchestrator.readmodel.ReviewFixFindings fixFindings;
    @Inject WorkReviewFixRows fixRows;
    @Inject ReviewRoundLock rounds;
    @Inject ReviewLifecycleService lifecycle;
    @Inject WorkReviewChecks checks;
    @Inject WorkReviewFixModel models;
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
    /** @param runToken the run whose result the row held: what the findings read after must still belong to */
    record Observation(String review,String workspace,String slug,String reason,String runToken,int round,boolean open) {}

    @Scheduled(every="${spire.work-delivery-interval:5s}",concurrentExecution=Scheduled.ConcurrentExecution.SKIP)
    public void drain() {
        List<String> ids=new ArrayList<>();
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement("SELECT id FROM work_item WHERE phase='review' AND workflow_status='active' ORDER BY updated_at LIMIT 20");ResultSet rs=ps.executeQuery()) {
            while(rs.next())ids.add(rs.getString(1));
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
        for(String id:ids)advance(id);
    }
    public void advance(String id) {
        var item=store.load(id);if(item==null || !"review".equals(item.phase()) || !"active".equals(item.workflowStatus()))return;
        WorkExecution execution=item.progress().execution();
        if(execution==null || execution.pullRequest()==null){waiting(item,"delivered_pr_required");return;}
        if(Boolean.TRUE.equals(execution.pullRequest().draft()) && !ensureMarkedReady(item,execution))return;
        ensureReviewerRequested(item,execution);
        Observation observed=observe(item);
        // A person's /fix the loop waited for has pushed: hand over, since nothing re-reviews the head the item holds.
        if("review_head_not_observed".equals(observed.reason()) && WorkReviewFixes.waitedForManualFix(WorkItemTransitions.facts(store.history(id)),item)
                && !fixRows.manualFixLiveNow(observed.review())){reviewFixes.manualFixPushed(item,observed.review());return;}
        if ("review_skipped".equals(observed.reason()) && reviewAuto(item) && observed.open()
                && observed.runToken() != null && observed.round() > 0 && failedChecks(observed, execution)) {
            repairChecks(item, observed);
            return;
        }
        if(observed.reason()!=null){waiting(item,observed.reason());return;}
        var detail=reviews.loadDetail(observed.workspace(),observed.slug(),execution.pullRequest().number()).orElse(null);
        if(detail==null || !detail.id().equals(observed.review()) || !detail.sha().equals(execution.head())
                || !"completed".equals(detail.status()) || detail.degraded()) {waiting(item,"review_result_pending");return;}
        dev.codespire.orchestrator.repository.BlockingRule rule=ruleOf(item,detail.id());
        // One read of the review: what blocks and what is open come from the same result, the posted run observed above.
        var open=fixFindings.read(detail.id(),rule);
        if(!open.postedAt(execution.head(),observed.runToken())){waiting(item,"review_result_pending");return;}
        if (fixRows.anyFixing(id, item.generation())) {
            var result = rounds.holding(observed.review(), () -> transitions.underLock(id, (c, history, current) -> {
                if (!sameAttempt(item, current) || !observed.equals(observe(c, current, true))) return null;
                // A re-run can already be admitted while its header is still being projected.
                if (lifecycle.currentState(observed.review()).round() > observed.round()) return null;
                var posted = fixFindings.read(c, observed.review(), rule);
                if (!posted.equals(open)) return null;
                reviewFixes.reviewed(c, WorkItemTransitions.facts(history), observed.review(), posted);
                return new WorkItemTransitions.Outcome(200, "review_observed", current);
            }));
            if (result == null) return;
        }
        if(!open.blocking().isEmpty()) {
            // Review mode auto fixes the findings itself, after a land fix too (artyomsv/code-spire#623): what blocks starts a
            // batch, and the batch fixes every open finding, the blocking ones first. The loop ends when nothing blocks; the
            // repository's severity ladder lowers what blocks as rounds go on. A head fixed once already waits for a person.
            if(reviewAuto(item)) {
                WorkItemTransitions.Outcome fixed=reviewFixes.request(new WorkReviewFixes.Request(item,detail.id(),rule,observed.runToken()));
                if(WorkReviewFixes.MANUAL_FIX_RUNNING.equals(fixed.reason())){waiting(item,WorkReviewFixes.MANUAL_FIX_RUNNING);return;}
                if(!Set.of("review_fix_already_made","review_fix_not_auto").contains(fixed.reason()))return;
                waiting(item,"review_blockers_open");
                return;
            }
            // A land fix the reviewer holds goes to the operator with the review; no agent fixes findings in this loop (§6).
            if(WorkItemLifecycle.landFixInProgress(WorkItemTransitions.facts(store.history(id))))landTransitions.landFixReviewBlocked(id,item.progress().attemptId());
            else waiting(item,"review_blockers_open");
            return;
        }
        // Review spend already belongs to the existing reviewer ledger. Merely observing it is not another call.
        transitions.complete(id,new WorkItemTransitions.PhaseResult(item.progress().attemptId(),true,0,0,0,true,execution.reviewed(observed.review())));
    }
    static boolean sameAttempt(WorkItemEvent seen, WorkItemEvent item) {
        return "review".equals(item.phase()) && "active".equals(item.workflowStatus())
                && item.generation() == seen.generation() && item.sourceId().equals(seen.sourceId())
                && item.repositoryId().equals(seen.repositoryId()) && item.policyRevision() == seen.policyRevision()
                && item.policy().equals(seen.policy()) && item.progress().attemptId() != null
                && item.progress().attemptId().equals(seen.progress().attemptId())
                && seen.progress().execution().equals(item.progress().execution());
    }

    private boolean failedChecks(Observation observed, WorkExecution execution) {
        ReviewState state = lifecycle.currentState(observed.review());
        return state.status() == ReviewState.Status.CANCELLED && ChecksWaitStatus.CHECKS_FAILED.equals(state.cancelReason())
                && observed.round() == state.round() && execution.head().equals(state.currentCommit());
    }

    private void repairChecks(WorkItemEvent seen, Observation observed) {
        var source = sources.get(seen.sourceId()).orElseThrow();
        var execution = seen.progress().execution();
        if (!seen.repositoryId().equals(source.repositoryId())
                || !observed.review().equals(ReviewIds.reviewId(source.repository(), execution.pullRequest().number()))) return;
        long policyRevision = policies.get(source.repositoryId()).revision();
        var evidence = checks.read(seen);
        if (evidence.outcome() == WorkReviewChecks.Outcome.PENDING || evidence.outcome() == WorkReviewChecks.Outcome.SUPERSEDED)
            return; // The check resolver owns a green rerun and its new review.
        boolean sameModel = models.sameModel(seen);
        String review = observed.review();
        // The round lock owns a separate connection and outlives the item transaction's commit.
        rounds.holding(review, () -> transitions.underLock(seen.workItemId(), (c, history, item) -> {
            if (!sameAttempt(seen, item) || !reviewAuto(item)) return null;
            var current = sources.get(c, item.sourceId(), false).orElseThrow();
            if (!source.repositoryId().equals(current.repositoryId()) || !source.repository().equals(current.repository())
                    || !WorkItemTransitions.authority(source).equals(WorkItemTransitions.authority(current))
                    || policyRevision != policies.get(c, current.repositoryId(), false).revision()) return null;
            WorkReviewFixRows.lock(c, review);
            if (!observed.equals(observe(c, item, true)) || !stillSkipped(c, item, observed)
                    || !failedChecks(observed, item.progress().execution())) return null;
            WorkReviewFixRows.withdrawStale(c, review);
            if (WorkReviewFixRows.manualFixLive(c, review)) {
                if (!WorkReviewFixes.MANUAL_FIX_RUNNING.equals(item.reason()))
                    store.appendDecision(c, history, WorkItemLifecycle.state(item, "active", WorkReviewFixes.MANUAL_FIX_RUNNING,
                            "REVIEW_WAITING", item.gate(), item.progress()), "review-wait:" + UUID.randomUUID());
                return null;
            }
            return reviewFixes.checks(c, history, review, evidence, sameModel);
        }));
    }

    // Revival claims the row before taking the round lock. Freeze the claim through the item commit.
    private static boolean stillSkipped(Connection c, WorkItemEvent item, Observation observed) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("""
                SELECT 1 FROM review_checks_wait WHERE review_id=? AND repository_id=? AND head_commit=?
                  AND round=? AND state='skipped' FOR SHARE
                """)) {
            ps.setString(1, observed.review());
            ps.setObject(2, item.repositoryId());
            ps.setString(3, item.progress().execution().head());
            ps.setInt(4, observed.round());
            try (ResultSet rs = ps.executeQuery()) { return rs.next(); }
        }
    }

    /**
     * The rule the open findings that hold the item's pull request are counted with: the one the last posted verdict was
     * decided with (V115, severity ladder); an unknown repository counts at BLOCKER, the rule before the setting.
     */
    private dev.codespire.orchestrator.repository.BlockingRule ruleOf(WorkItemEvent item,String reviewId) {
        dev.codespire.orchestrator.repository.BlockApprovalAt level=repositories.blockApprovalAt(item.repositoryId())
                .orElse(dev.codespire.orchestrator.repository.BlockApprovalAt.DEFAULT);
        // At every level, not only Minor: a finding in a document does not hold a repository at Major either.
        return dev.codespire.orchestrator.repository.BlockingRule.of(level,
                new dev.codespire.orchestrator.pipeline.ReviewRounds(runs,reviews,repositories).lastPosted(reviewId).orElse(null));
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
    private void ensureReviewerRequested(WorkItemEvent item,WorkExecution execution) {
        long pr=execution.pullRequest().number();String delivery="reviewer-request:"+item.progress().attemptId()+":"+pr;
        try(Connection c=dataSource.getConnection()) {
            if(WorkItemControl.received(c,item.workItemId(),REQUEST_CHANNEL,delivery) || reviewPostedForHead(c,item,execution))return;
            String outcome=requestReviewer(item,execution);
            if(outcome!=null)WorkItemControl.receipt(c,item.workItemId(),REQUEST_CHANNEL,delivery,outcome);
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
    }
    /** On row absence or a different head, not on observe()'s reason: that string is the same for no row and a degraded one. */
    private boolean reviewPostedForHead(Connection c,WorkItemEvent item,WorkExecution execution) throws SQLException {
        try(PreparedStatement ps=c.prepareStatement("SELECT commit_sha,status FROM review_status WHERE repository_id=? AND pr_id=?")) {
            ps.setObject(1,item.repositoryId());ps.setLong(2,execution.pullRequest().number());
            try(ResultSet rs=ps.executeQuery()) {
                return rs.next() && execution.head().equals(rs.getString("commit_sha")) && !UNDER_WAY.contains(rs.getString("status"));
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
            LOG.warnf("work item %s: requesting reviewer %s on pull request %d failed (%s); it is tried again on the next pass",item.workItemId(),login,execution.pullRequest().number(),fault.getClass().getSimpleName());
            return null;
        }
    }
    private dev.codespire.contract.scm.RepoRef repositoryOf(WorkItemEvent item) {
        try(Connection c=dataSource.getConnection()) {
            return sources.get(c,item.sourceId(),false).orElseThrow(()->new IllegalStateException("Work source "+item.sourceId()+" is missing")).repository();
        }catch(SQLException failure){throw WorkSourceRegistry.database(failure);}
    }
    private Observation observe(WorkItemEvent item) {
        try (Connection c = dataSource.getConnection()) {
            return observe(c, item, false);
        } catch (SQLException failure) { throw WorkSourceRegistry.database(failure); }
    }
    private Observation observe(Connection c, WorkItemEvent item, boolean lock) throws SQLException {
        WorkExecution execution = item.progress().execution();
        try(PreparedStatement ps=c.prepareStatement("SELECT * FROM review_status WHERE repository_id=? AND pr_id=?" + (lock ? " FOR SHARE" : ""))) {
            ps.setObject(1,item.repositoryId());ps.setLong(2,execution.pullRequest().number());
            try(ResultSet rs=ps.executeQuery()) {
                if(!rs.next())return new Observation(null,null,null,"review_result_pending",null,0,false);
                String review=rs.getString("review_id"),reason=null;
                // A review of this head that is still running, or that failed, says so: "the review and its posted
                // result do not both cover this build" is true then, and told the operator nothing (item #41).
                String status=rs.getString("status");
                if(!execution.head().equals(rs.getString("commit_sha")))reason="review_head_not_observed";
                else if("failed".equals(status))reason="review_failed";
                // Only a review on its way is in progress. Refused, cancelled, superseded and observed reviews are
                // over, and saying "reviewing now" about them for ever is what item #41 set out to stop.
                else if(UNDER_WAY.contains(status))reason="review_in_progress";
                else if(!"completed".equals(status))reason="review_"+status;
                else if(!execution.head().equals(rs.getString("last_posted_commit")))reason="review_head_not_observed";
                else if(rs.getBoolean("degraded"))reason="review_result_pending";
                else if(!"OPEN".equals(rs.getString("pr_state")) || rs.getTimestamp("archived_at")!=null)reason="review_pr_not_open";
                else if(!readable(rs.getString("findings_json"),review,false) || !readable(rs.getString("open_findings_json"),review,false)
                        || !readable(rs.getString("reconciliation_json"),review,true))reason="review_evidence_unreadable";
                return new Observation(review,rs.getString("workspace"),rs.getString("slug"),reason,rs.getString("run_token"),
                        rs.getInt("run_round"), "OPEN".equals(rs.getString("pr_state")) && rs.getTimestamp("archived_at")==null);
            }
        }
    }
    private boolean readable(String stored,String id,boolean optional) {
        if(stored==null)return optional;
        String json;
        try {json=encryption.decryptString(stored,id);}catch(RuntimeException legacy){json=stored;}
        try {
            var array=mapper.readTree(json);if(!array.isArray())return false;
            for(var entry:array) {
                if(!entry.isObject() || !entry.path("loc").isTextual() || !entry.path("msg").isTextual()
                        || !Set.of("critical","warning","suggestion","nit").contains(entry.path("sev").asText()))return false;
                if(optional && !Set.of("RESOLVED","STILL_OPEN","ACKNOWLEDGED","SUPERSEDED","UNCHANGED").contains(entry.path("status").asText()))return false;
            }
            return true;
        }catch(Exception unreadable){return false;}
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
