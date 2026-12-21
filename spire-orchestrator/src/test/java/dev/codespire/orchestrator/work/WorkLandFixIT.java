package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.*;
import dev.codespire.contract.review.*;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.*;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import java.sql.*;
import java.util.*;
import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * A code refusal at land is fixed on the same pull request (M4 land, spec §7.5, A6, A7, A9): the item rewinds to
 * build, the fix runs on the item branch from the approved head, verify runs, deliver pushes with the lease and keeps
 * the pull request, the reviewer looks again, and a new land gate opens on the new head. The sweep, the decider, the
 * assembly, the dispatcher, delivery and review are production; GitHub is WireMock and the run worker is the bus.
 */
@QuarkusTest
@TestSecurity(user="TEST-land-admin",roles="spire-admin")
class WorkLandFixIT extends WorkLandFixture {
    static final String FIXED="f".repeat(40),PERSON="900123";
    @Inject WorkGateChannels channels;
    @Inject dev.codespire.encryption.EncryptionService encryption;
    final List<RunCommand.PublishWorkRun> publications=new ArrayList<>();
    int reviewEvents=1;

    // The fixture's transport answers Dispatched and keeps nothing; the permit a land fix is given is what these tests read.
    @BeforeEach void capturePublications() {
        QuarkusMock.installMockForType(new WorkPublicationTransport(){
            @Override public RunLaunch.Outcome publish(RunCommand.PublishWorkRun command){publications.add(command);return new RunLaunch.Dispatched();}
        },WorkPublicationTransport.class);
    }

    String itemBranch() {return heldCommands.getFirst().execution().branch();}
    RunCommand.ExecuteWorkRun dispatchedFix() {
        int before=heldCommands.size();dispatcher.drain();
        assertEquals(before+1,heldCommands.size(),"one fix run is dispatched");
        return heldCommands.getLast();
    }
    /** The fix reports its checkpoint and verify passes it. @return the deliver attempt */
    UUID built(String id,RunCommand.ExecuteWorkRun fix,String head) {
        saga.on(new RunResult.RunWorkReady(fix.runId(),fix.work(),head,List.of("TEST-file"),Map.of("INPUT",7L),9));
        return verifyPassed(id);
    }
    /** Deliver issues the permit, and the held publisher pushes the fix to the item branch. @return the permit */
    RunCommand.PublishWorkRun pushed(String id,RunCommand.ExecuteWorkRun fix,UUID attempt) {
        delivery.advance(attempt);
        RunCommand.PublishWorkRun permit=publications.getLast();
        saga.on(new RunResult.RunFinished(fix.runId(),"refs/heads/"+fix.execution().branch(),List.of("TEST-file"),List.of(),Map.of("INPUT",7L),false, List.of()));
        delivery.advance(attempt);
        return permit;
    }
    /** The reviewer's result on {@code head}, recorded the way the review pipeline records it. */
    void reviewedAt(String id,String head,boolean blocker) {
        WorkExecution execution=store.load(id).progress().execution();RepoRef repo=sources.get(source).orElseThrow().repository();
        review=ReviewIds.reviewId(repo,execution.pullRequest().number());
        FactoryRunProjection.RunView run=runs.find(execution.runId()).orElseThrow();
        reviews.claimRepository(review,repository,repo,901);
        reviews.registerHeader(review,repo,901,"TEST proposed work","TEST author","900123",run.branch(),run.baseBranch(),head,
                execution.pullRequest().url(),"github","reviewing",1);
        reviews.setPrState(review,"OPEN");
        List<Finding> findings=blocker?List.of(new Finding("TEST-file",null,Severity.BLOCKER,"TEST unresolved blocker",null)):List.of();
        ReviewResult result=new ReviewResult(findings,"TEST measured review",ModelUsage.of("TEST-review-model",1,1),false,false);
        reviews.recordOutcome(review,result,ReviewProjection.STAGE_DONE);reviews.recordOpenFindings(review,result,List.of(),List.of());
        reviews.recordPosted(review,head,"TEST-summary", null);
        domain.on(EventEnvelope.domain(review,reviewEvents++,"TEST-review-completed",null,new DomainEvent.ReviewCompleted(head,"TEST-summary")));
    }
    /** One whole fix of an approved land the sweep just turned into a fix, up to the land gate on {@code head}. */
    RunCommand.PublishWorkRun fixedTo(String id,String head) {
        RunCommand.ExecuteWorkRun fix=dispatchedFix();
        RunCommand.PublishWorkRun permit=pushed(id,fix,built(id,fix,head));
        assertEquals("review",store.load(id).phase(),store.load(id).reason());
        reviewedAt(id,head,false);observer.advance(id);
        WorkItemEvent item=store.load(id);
        assertEquals("land",item.phase());assertEquals("waiting_approval",item.workflowStatus(),item.reason());
        assertEquals(head,item.gate().artifact(),"the new land gate is on the fixed head");
        return permit;
    }
    String latestEffect(String id,String column) throws SQLException {
        try(Connection c=dataSource.getConnection();PreparedStatement ps=c.prepareStatement(
                "SELECT "+column+" FROM work_land_effect WHERE work_item_id=? ORDER BY created_at DESC LIMIT 1")) {
            ps.setString(1,id);try(ResultSet rs=ps.executeQuery()){assertTrue(rs.next(),"no land effect");return rs.getString(1);}
        }
    }
    void handedAtLand(String id,String reason) {
        WorkItemEvent item=store.load(id);
        assertEquals("land",item.phase());assertEquals("awaiting_input",item.workflowStatus());assertEquals(reason,item.reason());
    }
    /** Retry land as the operator, on the pull request head the test's GitHub reports. */
    WorkItemTransitions.Outcome retryLand(String id) {
        return control.retryLand(new WorkItemControl.LandRequest(id,store.history(id).size(),"TEST-land-admin","TEST-retry land"));
    }
    void fixAttempts(int attempts) {
        landSettings.save(repository,new LandSettings.Input(0,"merge","comment",attempts),"TEST-land-admin");
    }
    long pullRequestsOpened() {return forge.countRequestsMatching(postRequestedFor(urlPathEqualTo("/repos/"+scope+"/pulls")).build()).getCount();}
    IntegrationEvent.RepositoryActivity onGitHub(String id,String kind,String sender,String mergedBy) {
        WorkItemEvent item=store.load(id);
        return new IntegrationEvent.RepositoryActivity(sources.get(source).orElseThrow().repository(),kind,sender,"refs/heads/"+item.control().branch(),
                HEAD,item.progress().execution().pullRequest().number(),null,null,false).withMergedBy(mergedBy);
    }

    @Test void aFailedCheckRunsOneFixAndOpensANewLandGate() throws Exception {
        String id=approved();String branch=itemBranch();PullRequestRef pullRequest=store.load(id).progress().execution().pullRequest();
        openAt(HEAD,"unstable","failure");
        land.drain();
        assertEquals(1,fixes(id));
        WorkItemEvent fixing=store.load(id);
        assertEquals("build",fixing.phase());assertEquals("active",fixing.workflowStatus(),fixing.reason());assertNull(fixing.gate(),"no build gate");
        assertEquals(pullRequest,fixing.progress().execution().pullRequest(),"the pull request survives the rewind");
        assertEquals("fixing",latestEffect(id,"state"));
        WorkItemResource.LandView during=resource.get(id).land();
        assertTrue(during.fixInProgress());assertEquals(1,during.attempt());assertEquals(3,during.attemptsAllowed());
        assertEquals(dev.codespire.contract.port.PullRequestLander.Checks.FAILED,during.checks().state(),"the operator still reads what failed");

        RunCommand.ExecuteWorkRun fix=dispatchedFix();
        assertEquals(branch,fix.execution().branch(),"the fix pushes to the item branch");
        assertEquals(branch,fix.execution().baseBranch(),"and clones it");
        assertEquals(HEAD,fix.execution().baseCommit(),"at the approved head");
        assertTrue(fix.execution().pushesToAnExistingBranch());assertEquals("main",fix.execution().protectedBranch());
        assertNull(fix.execution().startFromRunId(),"a land fix starts from the forge, not a retained checkpoint");
        assertTrue(fix.execution().prompt().contains("TEST-ci"),"the prompt names the failed check");
        assertEquals(branch,store.load(id).control().branch());

        RunCommand.PublishWorkRun permit=pushed(id,fix,built(id,fix,FIXED));
        assertEquals(HEAD,permit.permit().expectedRemoteHead(),"the push holds the lease on the approved head");
        assertEquals(FIXED,permit.permit().head());
        assertEquals(1,pullRequestsOpened(),"the pull request is reused, never opened again");
        WorkItemEvent reviewing=store.load(id);
        assertEquals("review",reviewing.phase());assertEquals(pullRequest,reviewing.progress().execution().pullRequest());
        assertEquals(FIXED,reviewing.progress().execution().head());

        reviewedAt(id,FIXED,false);observer.advance(id);
        WorkItemEvent gated=store.load(id);
        assertEquals("land",gated.phase());assertEquals("waiting_approval",gated.workflowStatus());assertEquals(FIXED,gated.gate().artifact());
        assertFalse(resource.get(id).land().fixInProgress(),"the new land gate ends the fix");
        assertEquals(0,merges());
    }
    @Test void aConflictAsksForABaseMerge() throws Exception {
        String id=approved();openAt(HEAD,"dirty",null);
        land.drain();
        assertEquals(1,fixes(id));assertEquals("land_conflict",latestEffect(id,"reason"));
        RunCommand.ExecuteWorkRun fix=dispatchedFix();
        assertTrue(fix.execution().prompt().contains("refs/spire-base/main"),"the agent is told to merge the fetched base");
        assertEquals("main",fix.execution().protectedBranch(),"the run unit fetches the pull request's base");
        assertEquals(BASE,fix.mergedBaseTip(),"the base tip the land effect read");
        RunCommand.PublishWorkRun permit=pushed(id,fix,built(id,fix,FIXED));
        assertEquals(BASE,permit.permit().mergedBaseTip());assertEquals(HEAD,permit.permit().expectedRemoteHead());
    }
    @Test void aFailedCheckFixCarriesNoBaseTip() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");
        land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();
        assertNull(fix.mergedBaseTip());
        assertNull(pushed(id,fix,built(id,fix,FIXED)).permit().mergedBaseTip());
    }
    @Test void behindSpendsNoAttempt() throws Exception {
        fixAttempts(1);
        String id=approved();openAt(HEAD,"behind",null);
        land.drain();assertEquals(1,fixes(id));
        fixedTo(id,FIXED);approve(id);
        openAt(FIXED,"behind",null);land.drain();
        assertEquals(2,fixes(id));assertEquals("build",store.load(id).phase());assertEquals("active",store.load(id).workflowStatus());
    }
    // A free behind fix earlier in the generation does not count when a later failure is weighed, nor on the screen (§7.5).
    @Test void anEarlierBehindFixSpendsNoAttemptLater() throws Exception {
        fixAttempts(1);
        String id=approved();openAt(HEAD,"behind",null);
        land.drain();assertEquals(1,fixes(id));
        fixedTo(id,FIXED);approve(id);
        openAt(FIXED,"unstable","failure");land.drain();
        assertEquals(2,fixes(id),"the failure still has its one attempt");
        assertEquals("build",store.load(id).phase());assertEquals("active",store.load(id).workflowStatus(),store.load(id).reason());
        assertEquals(1,resource.get(id).land().attempt(),"attempt 1 of 1, the behind fix not counted");
    }
    @Test void zeroAttemptsHandsAFailedCheckButStillMergesBehindBase() throws Exception {
        fixAttempts(0);
        String id=approved();openAt(HEAD,"behind",null);
        land.drain();assertEquals(1,fixes(id),"behind is fixed even with no attempts");
        fixedTo(id,FIXED);approve(id);
        openAt(FIXED,"unstable","failure");land.drain();
        assertEquals(1,fixes(id));handedAtLand(id,"land_fix_attempts_exhausted");
        assertEquals("handed",latestEffect(id,"state"));
    }
    @Test void theSecondFailureWithOneAttemptIsExhausted() throws Exception {
        fixAttempts(1);
        String id=approved();openAt(HEAD,"unstable","failure");
        land.drain();assertEquals(1,fixes(id));
        fixedTo(id,FIXED);approve(id);
        openAt(FIXED,"unstable","failure");land.drain();
        assertEquals(1,fixes(id));handedAtLand(id,"land_fix_attempts_exhausted");
        assertEquals("land_fix_attempts_exhausted",latestEffect(id,"reason"));
        assertEquals("land_checks_failed",latestEffect(id,"note"),"the hand-off names what the last fix would have fixed");
    }
    @Test void anItemOutOfRunsIsHandedNotStoppedDeeper() throws Exception {
        String id=approved();
        WorkItemEvent item=store.load(id);WorkProgress p=item.progress();
        append(id,WorkItemLifecycle.state(item,item.workflowStatus(),item.reason(),"TEST_RUNS_USED",item.gate(),new WorkProgress(p.attemptId(),p.attemptPhase(),
                p.attemptState(),p.reserved(),p.startedAt(),item.policy().limits().maxRunsPerItem(),p.steps(),p.wallSeconds(),p.costMillicents(),p.calls(),p.usageUnknown(),p.execution())));
        openAt(HEAD,"unstable","failure");
        land.drain();
        assertEquals(0,fixes(id));handedAtLand(id,"land_item_limit_reached");
        assertEquals("maxRunsPerItem",latestEffect(id,"note"));
        assertEquals(1,heldCommands.size(),"no fix run");
    }
    /** A land fix builds no plan step (A11): an item whose steps reached the step limit still gets its fix, never a hand-off. */
    @Test void anItemAtItsStepLimitStillGetsALandFix() throws Exception {
        String id=approved();
        WorkItemEvent item=store.load(id);WorkProgress p=item.progress();
        append(id,WorkItemLifecycle.state(item,item.workflowStatus(),item.reason(),"TEST_STEPS_USED",item.gate(),p.withSteps(item.policy().limits().maxStepsPerPlan())));
        openAt(HEAD,"unstable","failure");
        land.drain();
        assertEquals(1,fixes(id));
        WorkItemEvent fixing=store.load(id);
        assertEquals("build",fixing.phase());assertEquals("active",fixing.workflowStatus(),fixing.reason());
        dispatchedFix();
    }
    /** Review approve keeps the hand-off: only Review auto fixes findings (artyomsv/code-spire#623). */
    @Test void aBlockedReviewOfAFixIsHanded() throws Exception {
        String id=approved("autonomous-land-review-approve");openAt(HEAD,"unstable","failure");land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();pushed(id,fix,built(id,fix,FIXED));reviewGateAnswered(id);
        reviewedAt(id,FIXED,true);observer.advance(id);
        handedAtLand(id,"land_fix_review_blocked");
        assertEquals(1,fixes(id),"no attempt is spent on review findings");
        assertNull(store.load(id).gate());
    }
    /**
     * Review auto: the blocked review of a land fix starts a review fix on the fix's head. It ends the land fix, spends no
     * land attempt, and the review fix's run clones the fix's reviewed head, not the head land approved.
     */
    @Test void aBlockedReviewOfAFixUnderReviewAutoStartsAReviewFix() throws Exception {
        String id=approved();String branch=itemBranch();openAt(HEAD,"unstable","failure");land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();pushed(id,fix,built(id,fix,FIXED));
        reviewedAt(id,FIXED,true);observer.advance(id);
        WorkItemEvent item=store.load(id);
        assertEquals("build",item.phase());assertEquals("active",item.workflowStatus(),item.reason());
        assertEquals(1,fixes(id),"no land attempt is spent on review findings");
        assertFalse(WorkItemLifecycle.landFixInProgress(WorkItemTransitions.facts(store.history(id))),"the review fix ends the land fix");
        assertEquals(1,count("SELECT count(*) FROM work_review_fix WHERE work_item_id=? AND state='fixing' AND reviewed_head=?",id,FIXED));
        RunCommand.ExecuteWorkRun reviewFix=dispatchedFix();
        assertEquals(branch,reviewFix.execution().branch());assertEquals(FIXED,reviewFix.execution().baseCommit(),"from the head the review held");
        assertTrue(reviewFix.execution().prompt().contains("TEST unresolved blocker"),"the finding is in the prompt");
    }
    @Test void aBlockedReviewOutsideAFixStillWaits() throws Exception {
        String id=delivered(61,"autonomous-land-review-approve");
        reviewedAt(id,HEAD,true);observer.advance(id);
        assertEquals("review",store.load(id).phase());assertEquals("active",store.load(id).workflowStatus());
        assertEquals("review_blockers_open",store.load(id).reason());
    }
    @Test void aVerifyRetryInsideALandFixKeepsThePullRequestAndTheBranch() throws Exception {
        String id=approved();String branch=itemBranch();PullRequestRef pullRequest=store.load(id).progress().execution().pullRequest();
        openAt(HEAD,"unstable","failure");land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();
        saga.on(new RunResult.RunWorkReady(fix.runId(),fix.work(),FIXED,List.of("TEST-file"),Map.of("INPUT",7L),9));
        verifier.drain();verifyResults.apply(failed(verifies.getLast()));
        WorkItemEvent failed=store.load(id);
        assertEquals("verify",failed.phase());assertEquals("verify_failed",failed.reason());
        WorkItemTransitions.Outcome retry=transitions.answer(failed.gate().id(),failed.gate().version(),"TEST-retry-"+UUID.randomUUID(),true,null,"TEST-land-admin");
        assertEquals(200,retry.status(),retry.reason());
        WorkItemEvent rebuilding=store.load(id);
        assertEquals("build",rebuilding.phase());assertEquals("active",rebuilding.workflowStatus(),rebuilding.reason());
        // The verify gate the operator answered stays on the item, resolved; no build gate opens after it.
        assertEquals("APPROVED",rebuilding.gate().state());assertEquals("verify",rebuilding.gate().phase());
        assertEquals(pullRequest,rebuilding.progress().execution().pullRequest(),"the retry keeps the pull request");
        RunCommand.ExecuteWorkRun again=dispatchedFix();
        assertEquals(branch,again.execution().branch());assertEquals(branch,again.execution().baseBranch());
        assertEquals(HEAD,again.execution().baseCommit(),"from the approved head on the forge");
        assertNull(again.execution().startFromRunId(),"never from the failed checkpoint");
        assertTrue(again.execution().pushesToAnExistingBranch());
        assertTrue(again.execution().prompt().contains("did not pass verification"),"the retry is told what verify found");
        assertTrue(again.execution().prompt().contains("TEST-ci"),"and still what the land refused");
    }
    @Test void aBuildProofWithAPullRequestOutsideAFixIsRefused() throws Exception {
        String id=admit("autonomous-land",61);register(id);dispatcher.drain();RunCommand.ExecuteWorkRun command=heldCommands.getLast();
        UUID attempt=store.load(id).progress().attemptId();
        WorkExecution proof=new WorkExecution(command.runId(),command.work(),HEAD,null,null,new PullRequestRef(901,"https://forge.example.test/TEST-pull/901",false),null,null);
        WorkItemTransitions.Outcome outcome=transitions.complete(id,new WorkItemTransitions.PhaseResult(attempt,true,0,0,0,true,proof));
        assertEquals(409,outcome.status());assertEquals("phase_evidence_mismatch",outcome.reason());
    }
    @Test void theFixRunsPushIsNotTakeover() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();dispatchedFix();
        channels.activity(repository,onGitHub(id,"push","TEST-bot",null),"TEST-fix-push");
        assertEquals("active",store.load(id).workflowStatus());assertEquals("build",store.load(id).phase());
        assertEquals(1,count("SELECT count(*) FROM work_activity_receipt WHERE work_item_id=? AND delivery_id='TEST-fix-push' AND outcome='recorded_machine'",id));
    }
    @Test void aHandMergeDuringAFixHoldsTheRunAndAccountsItsLateResult() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();
        mergedBy(PERSON);branchAt(HEAD,204);
        channels.activity(repository,onGitHub(id,"merged",PERSON,PERSON),"TEST-hand-merge-during-fix");
        landed(id);assertEquals(PERSON,store.load(id).progress().execution().landing().mergedBy());
        assertEquals(1,count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?",fix.runId()),"the running fix is held");
        long calls=store.load(id).progress().calls();
        saga.on(new RunResult.RunWorkReady(fix.runId(),fix.work(),FIXED,List.of("TEST-file"),Map.of("INPUT",7L),9));
        landed(id);
        assertTrue(store.history(id).stream().anyMatch(event->"LATE_BUILD_RESULT".equals(((WorkItemEvent)event.payload()).milestone())),"its late result is accounted");
        assertEquals(calls+1,store.load(id).progress().calls());
        assertEquals(1,count("SELECT count(*) FROM work_run_effect WHERE run_id=? AND ready_processed",fix.runId()),"and not left for redelivery");
    }
    @Test void aLateVerifyResultIsAccountedNotFailed() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();
        saga.on(new RunResult.RunWorkReady(fix.runId(),fix.work(),FIXED,List.of("TEST-file"),Map.of("INPUT",7L),9));
        verifier.drain();RunCommand.VerifyWork verify=verifies.getLast();
        mergedBy(PERSON);branchAt(HEAD,204);
        channels.activity(repository,onGitHub(id,"merged",PERSON,PERSON),"TEST-hand-merge-during-verify");
        landed(id);
        long wall=store.load(id).progress().wallSeconds();
        verifyResults.apply(passed(verify));
        landed(id);
        assertEquals(wall+1,store.load(id).progress().wallSeconds(),"the verify's time counts toward the item");
        assertEquals(0,count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND reason='item_not_active'",verify.attemptId()));
        assertEquals(1,count("SELECT count(*) FROM work_verify_effect WHERE attempt_id=? AND state='applied'",verify.attemptId()));
    }
    @Test void aCloseDuringAFixHoldsTheRun() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();
        channels.activity(repository,onGitHub(id,"closed",PERSON,null),"TEST-close-during-fix");
        WorkItemEvent item=store.load(id);
        assertEquals("stopped",item.workflowStatus());assertEquals("pr_closed_by_human",item.reason());
        assertEquals(1,count("SELECT count(*) FROM work_run_hold_outbox WHERE run_id=?",fix.runId()),"the running fix is held");
    }
    @Test void aCloseBeforeTheFixIsDispatchedRefusesItsRun() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        channels.activity(repository,onGitHub(id,"closed",PERSON,null),"TEST-close-before-dispatch");
        assertEquals("pr_closed_by_human",store.load(id).reason());
        assertEquals(1,count("SELECT count(*) FROM work_run_effect WHERE work_item_id=? AND state='refused' AND reason='work_item_invalidated'",id));
        dispatcher.drain();assertEquals(1,heldCommands.size(),"no fix run after the close");
    }
    @Test void readmitIsRefusedWhileALandFixIsInProgress() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        // A tracker outage the fix waits out: recheck answers it, and the pull request stays open meanwhile.
        WorkItemEvent fixing=store.load(id);
        append(id,WorkItemLifecycle.state(fixing,"awaiting_input","TEST-source-unavailable","AUTHORITY_UNAVAILABLE",fixing.gate(),fixing.progress()));
        long generation=store.load(id).generation();
        WorkItemTransitions.Outcome readmit=transitions.resume(id,store.history(id).size(),true);
        assertEquals(409,readmit.status());assertEquals("readmission_land_pending",readmit.reason());
        assertEquals(generation,store.load(id).generation());
        assertTrue(resource.get(id).land().fixInProgress());
    }

    // --- a fix that stops short of its next land gate is handed, never wedged (review of slice 7b) ---
    /** No build or review attempt of this item is left started, so the next one in this generation can start. */
    void noAttemptLeftStarted(String id) throws SQLException {
        assertEquals(0,count("SELECT count(*) FROM work_phase_attempt WHERE work_item_id=? AND state='started'",id));
    }
    @Test void aFixStoppedBeforeItsRunIsHandedAndCanLandAgain() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        // An assembly refusal stops the fix build before any run: the pull request stays open.
        execute("UPDATE llm_model SET pricing_mode='METERED' WHERE id=?",modelId);dispatcher.drain();
        handedAtLand(id,"land_fix_stopped");
        assertEquals("handed",latestEffect(id,"state"));assertEquals("land_fix_stopped",latestEffect(id,"reason"));
        assertTrue(latestEffect(id,"note").startsWith("model_pricing_incomplete"),"the land step names what stopped the fix");
        WorkItemEvent item=store.load(id);
        assertEquals(HEAD,item.progress().execution().head(),"handed on the head that was approved");
        assertNotNull(item.progress().execution().pullRequest());
        assertFalse(resource.get(id).land().fixInProgress());noAttemptLeftStarted(id);
        long generation=item.generation();
        WorkItemTransitions.Outcome readmit=transitions.resume(id,store.history(id).size(),true);
        assertEquals(409,readmit.status());assertEquals("readmission_land_pending",readmit.reason());
        assertEquals(generation,store.load(id).generation());
        // Recheck is refused there (amendment 3); Retry land opens a fresh gate on that head.
        WorkItemTransitions.Outcome recheck=transitions.resume(id,store.history(id).size(),false);
        assertEquals(409,recheck.status());assertEquals("retry_land_required",recheck.reason());
        WorkItemTransitions.Outcome retry=retryLand(id);
        assertEquals(200,retry.status(),retry.reason());
        WorkItemEvent gated=store.load(id);
        assertEquals("land",gated.phase());assertEquals("waiting_approval",gated.workflowStatus());assertEquals(HEAD,gated.gate().artifact());
        approve(id);
        assertEquals("land",store.load(id).phase());
    }
    @Test void aFixWhoseVerifyIsStoppedIsHandedOnTheApprovedHead() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();
        saga.on(new RunResult.RunWorkReady(fix.runId(),fix.work(),FIXED,List.of("TEST-file"),Map.of("INPUT",7L),9));
        verifier.drain();verifyResults.apply(failed(verifies.getLast()));
        WorkGate gate=store.load(id).gate();
        WorkItemTransitions.Outcome stop=transitions.answer(gate.id(),gate.version(),"TEST-stop-"+UUID.randomUUID(),false,null,"TEST-land-admin");
        assertEquals(200,stop.status(),stop.reason());
        handedAtLand(id,"land_fix_stopped");
        assertEquals("verify_stopped_by_operator",latestEffect(id,"note"));
        assertEquals(HEAD,store.load(id).progress().execution().head(),"never the fix's unpushed checkpoint");
        assertEquals(1,count("SELECT count(*) FROM work_item_gate WHERE id=? AND state='REJECTED'",gate.id()),"the operator's answer is kept");
        noAttemptLeftStarted(id);
    }
    // Every way a fix stops goes through decide(), which hands it; these two reach the gate-expiry and the transition sites.
    @Test void aFixWhoseVerifyGateExpiresIsHanded() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();
        saga.on(new RunResult.RunWorkReady(fix.runId(),fix.work(),FIXED,List.of("TEST-file"),Map.of("INPUT",7L),9));
        verifier.drain();verifyResults.apply(failed(verifies.getLast()));
        WorkGate gate=store.load(id).gate();assertEquals("verify",gate.phase());
        clockAt(gate.expiresAt().plusSeconds(1));
        transitions.expire(gate.id());
        handedAtLand(id,"land_fix_stopped");
        assertEquals("gate_expired",latestEffect(id,"note"));
        assertEquals(HEAD,store.load(id).progress().execution().head(),"never the fix's unpushed checkpoint");
        noAttemptLeftStarted(id);
    }
    @Test void aFixThatSpendsTheWallClockBeforeDeliverIsHanded() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();
        saga.on(new RunResult.RunWorkReady(fix.runId(),fix.work(),FIXED,List.of("TEST-file"),Map.of("INPUT",7L),9));
        verifier.drain();RunCommand.VerifyWork verify=verifies.getLast();
        // Verify time counts toward the item's wall clock: a verify as long as the limit leaves deliver past it.
        long limit=store.load(id).policy().limits().maxWallClockSeconds();
        List<WorkVerification.CheckResult> checks=verify.commands().stream().map(command->new WorkVerification.CheckResult(command,0,limit*1000,"TEST-tail")).toList();
        verifyResults.apply(new RunVerification.RunWorkVerified(verify.runId(),verify.work(),
                new WorkVerification(verify.attemptId(),verify.head(),WorkVerification.Outcome.PASSED,null,checks)));
        handedAtLand(id,"land_fix_stopped");
        assertEquals("policy_cap_reached",latestEffect(id,"note"));
        noAttemptLeftStarted(id);
    }
    @Test void aFixWhosePushFailsIsHanded() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();UUID attempt=built(id,fix,FIXED);
        delivery.advance(attempt);
        saga.on(new RunResult.RunFinished(fix.runId(),null,List.of(),List.of(),Map.of("INPUT",7L),false, List.of()));
        delivery.advance(attempt);
        handedAtLand(id,"land_fix_stopped");
        assertEquals("publication_failed",latestEffect(id,"note"));
        assertEquals(1,count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id=? AND state='refused'",attempt));
        assertEquals(HEAD,store.load(id).progress().execution().head());
        noAttemptLeftStarted(id);
    }
    @Test void aSecondFixAfterABlockedReviewReachesReview() throws Exception {
        String id=approved("autonomous-land-review-approve");openAt(HEAD,"unstable","failure");land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();pushed(id,fix,built(id,fix,FIXED));reviewGateAnswered(id);
        reviewedAt(id,FIXED,true);observer.advance(id);
        handedAtLand(id,"land_fix_review_blocked");noAttemptLeftStarted(id);
        openAt(FIXED,"unstable","failure");
        assertEquals(200,retryLand(id).status());approve(id);
        String second="9".repeat(40);
        openAt(FIXED,"unstable","failure");land.drain();
        assertEquals(2,fixes(id));
        RunCommand.ExecuteWorkRun again=dispatchedFix();pushed(id,again,built(id,again,second));reviewGateAnswered(id);
        WorkItemEvent reviewing=store.load(id);
        assertEquals("review",reviewing.phase());assertEquals("active",reviewing.workflowStatus(),reviewing.reason());
        assertEquals(second,reviewing.progress().execution().head());
    }
    @Test void anExhaustedFixCanStartAnotherLandAttempt() throws Exception {
        fixAttempts(0);
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        handedAtLand(id,"land_fix_attempts_exhausted");noAttemptLeftStarted(id);
        assertEquals(200,retryLand(id).status());
        approve(id);
        assertEquals("land",store.load(id).phase());assertEquals("phase_started",store.load(id).reason());
    }

    // --- a kept pull request's delivery that was claimed but not completed (review of slice 7b) ---
    /** The fix pushed and its kept pull request claimed for delivery, then the process died before delivery completed. */
    UUID claimedNotCompleted(String id) throws Exception {
        RunCommand.ExecuteWorkRun fix=dispatchedFix();UUID attempt=built(id,fix,FIXED);
        delivery.advance(attempt);
        saga.on(new RunResult.RunFinished(fix.runId(),"refs/heads/"+fix.execution().branch(),List.of("TEST-file"),List.of(),Map.of("INPUT",7L),false, List.of()));
        PullRequestRef kept=store.load(id).progress().execution().pullRequest();
        executeWith("UPDATE work_delivery_effect SET state='proposing',request=? WHERE attempt_id=?",
                encryption.encrypt(mapper.writeValueAsBytes(kept),"work-delivery-request:"+attempt),attempt);
        return attempt;
    }
    @Test void aKeptPullRequestLeftProposingCompletesDelivery() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        UUID attempt=claimedNotCompleted(id);
        delivery.advance(attempt);
        assertEquals("review",store.load(id).phase(),store.load(id).reason());
        assertEquals(1,count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id=? AND state='delivered'",attempt));
        assertEquals(1,pullRequestsOpened(),"the kept pull request, never a new one");
    }
    @Test void aHandMergeAfterAKeptPushLeavesTheItemLanded() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        UUID attempt=claimedNotCompleted(id);
        mergedBy(PERSON);branchAt(HEAD,204);
        channels.activity(repository,onGitHub(id,"merged",PERSON,PERSON),"TEST-hand-merge-after-kept-push");
        landed(id);
        delivery.advance(attempt);
        landed(id);
        assertEquals("WORK_ITEM_LANDED",store.load(id).milestone(),"no refusal is written over the merge");
        assertEquals(0,count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id=? AND state='proposing'",attempt));
    }
    @Test void aTakeoverAfterAKeptPushObservesThePullRequestItKept() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        UUID attempt=claimedNotCompleted(id);
        channels.activity(repository,onGitHub(id,"push",PERSON,null),"TEST-takeover-after-kept-push");
        assertEquals("suspended",store.load(id).workflowStatus());
        delivery.advance(attempt);
        assertEquals(1,count("SELECT count(*) FROM work_delivery_effect WHERE attempt_id=? AND state='delivered' AND reason='publication_observed_after_takeover'",attempt));
        assertEquals("PUBLICATION_OBSERVED",store.load(id).milestone());
        assertEquals("suspended",store.load(id).workflowStatus());
    }
    @Test void aFailedFixRunIsHandedNotFailed() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();long calls=store.load(id).progress().calls();
        saga.on(new RunResult.RunFailed(fix.runId(),"AGENT_FAILED","TEST-agent failure",false,Map.of("INPUT",1L), List.of()));
        handedAtLand(id,"land_fix_run_failed");
        assertEquals(calls+1,store.load(id).progress().calls(),"the failed run's usage is accounted");
        assertEquals(409,transitions.resume(id,store.history(id).size(),true).status(),"readmit would build beside the open pull request");
    }
    /** Only a plan step may finish empty (M4 slice 3, decision 14): an idle land fix is handed over, never looped. */
    @Test void anIdleLandFixIsStillHandedOver() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();
        assertFalse(fix.emptyAllowed(),"a land fix's publisher keeps today's missing-checkpoint failure");
        long verifies=count("SELECT count(*) FROM work_verify_effect WHERE work_item_id=?",id);
        saga.on(new RunResult.RunWorkReady(fix.runId(),fix.work(),HEAD,List.of(),Map.of("INPUT",1L),9).withEmpty(true));
        handedAtLand(id,"land_fix_run_failed");
        assertEquals(1,count("SELECT count(*) FROM work_run_effect WHERE run_id=? AND reason='phase_evidence_mismatch'",fix.runId()));
        assertEquals(verifies,count("SELECT count(*) FROM work_verify_effect WHERE work_item_id=?",id),"nothing is verified or delivered");
        assertEquals(1,fixes(id),"no second fix is counted");
    }
    /** A composed item has no plan steps (decision 14): an empty ready never verifies and delivers its unchanged base. */
    @Test void aComposedIdleBuildStillFails() throws Exception {
        String id=admit("autonomous-land",62);register(id);dispatcher.drain();
        RunCommand.ExecuteWorkRun build=heldCommands.getLast();
        assertFalse(build.emptyAllowed());
        saga.on(new RunResult.RunWorkReady(build.runId(),build.work(),build.execution().baseCommit(),List.of(),Map.of("INPUT",1L),9).withEmpty(true));
        assertEquals("build",store.load(id).phase());assertEquals("failed",store.load(id).workflowStatus());assertEquals("phase_failed",store.load(id).reason());
        assertEquals(1,count("SELECT count(*) FROM work_run_effect WHERE run_id=? AND reason='phase_evidence_mismatch'",build.runId()));
        assertEquals(0,count("SELECT count(*) FROM work_verify_effect WHERE work_item_id=?",id));
        assertEquals(0,count("SELECT count(*) FROM work_delivery_effect WHERE work_item_id=?",id));
    }
    @Test void aFailedBuildOutsideAFixStillFails() throws Exception {
        String id=admit("autonomous-land",61);register(id);dispatcher.drain();
        saga.on(new RunResult.RunFailed(heldCommands.getLast().runId(),"AGENT_FAILED","TEST-agent failure",false,Map.of("INPUT",1L), List.of()));
        assertEquals("build",store.load(id).phase());assertEquals("failed",store.load(id).workflowStatus());assertEquals("phase_failed",store.load(id).reason());
    }
    @Test void aLandFixRunGoesThroughTheBuildsSpendChecks() throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        execute("UPDATE llm_model SET pricing_mode='METERED' WHERE id=?",modelId);dispatcher.drain();
        assertEquals(1,heldCommands.size(),"no fix run without a price for every token type");
        WorkItemEvent refused=store.history(id).stream().map(event->(WorkItemEvent)event.payload())
                .filter(event->"WORK_ITEM_REFUSED".equals(event.milestone())).reduce((first,second)->second).orElseThrow();
        assertEquals("model_pricing_incomplete:INPUT,CACHED_INPUT,CACHE_WRITE,OUTPUT,REASONING",refused.reason(),"the refusal an ordinary build gets");
    }
}
