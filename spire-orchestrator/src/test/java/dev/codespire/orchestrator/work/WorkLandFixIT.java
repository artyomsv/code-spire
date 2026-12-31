package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.*;
import dev.codespire.contract.review.*;
import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.*;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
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
class WorkLandFixIT extends WorkLandFixFixture {
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"ordinary","unchanged","advanced"})
    void aFailedCheckRunsOneFixAndOpensANewLandGate(String scenario) throws Exception {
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

        String lease = "advanced".equals(scenario) ? MOVED : HEAD;
        if (!"ordinary".equals(scenario)) resumeFix(id, lease, dispatchedFix());
        RunCommand.ExecuteWorkRun fix=dispatchedFix();
        assertEquals(branch,fix.execution().branch(),"the fix pushes to the item branch");
        assertEquals(branch,fix.execution().baseBranch(),"and clones it");
        assertEquals(lease,fix.execution().baseCommit());
        assertTrue(fix.execution().pushesToAnExistingBranch());assertEquals("main",fix.execution().protectedBranch());
        assertNull(fix.execution().startFromRunId(),"a land fix starts from the forge, not a retained checkpoint");
        assertTrue(fix.execution().prompt().contains("TEST-ci"),"the prompt names the failed check");
        assertEquals(branch,store.load(id).control().branch());

        RunCommand.PublishWorkRun permit=pushed(id,fix,built(id,fix,FIXED));
        assertEquals(lease,permit.permit().expectedRemoteHead());
        assertEquals(FIXED,permit.permit().head());
        assertEquals(1,pullRequestsOpened(),"the pull request is reused, never opened again");
        WorkItemEvent reviewing=store.load(id);
        assertEquals("review",reviewing.phase());assertEquals(pullRequest,reviewing.progress().execution().pullRequest());
        assertEquals(FIXED,reviewing.progress().execution().head());
        assertEquals(1, fixes(id));

        reviewedAt(id,FIXED,false);observer.advance(id);
        WorkItemEvent gated=store.load(id);
        assertEquals("land",gated.phase());assertEquals("waiting_approval",gated.workflowStatus());assertEquals(FIXED,gated.gate().artifact());
        assertFalse(resource.get(id).land().fixInProgress(),"the new land gate ends the fix");
        assertEquals(0,merges());
    }
    @Test void aConflictIsMergedFromTheBaseBranchAsItIsNow() throws Exception {
        String id=approved();openAt(HEAD,"dirty",null);
        land.drain();
        assertEquals(1,fixes(id));assertEquals("land_conflict",latestEffect(id,"reason"));
        RunCommand.ExecuteWorkRun fix=dispatchedFix();
        for(String told:List.of("the build merged the base branch's commit `"+BASE_NOW+"`","Do not merge, rebase, reset or undo it","checked out at a merge the build made"))
            assertTrue(fix.execution().prompt().contains(told),fix.execution().prompt());
        assertEquals("main",fix.execution().protectedBranch(),"the run unit fetches the pull request's base");
        assertEquals(BASE_NOW,fix.mergedBaseTip(),"not GitHub's older base.sha");RunCommand.PublishWorkRun permit=pushed(id,fix,built(id,fix,FIXED));
        assertEquals(BASE_NOW,permit.permit().mergedBaseTip());assertEquals(HEAD,permit.permit().expectedRemoteHead());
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
    @Test void anItemOutOfRepairsIsHandedNotStoppedDeeper() throws Exception {
        String id=approved();
        repairsUsed(id,WorkProgress.REPAIRS_PER_ITEM);
        openAt(HEAD,"unstable","failure");
        land.drain();
        assertEquals(0,fixes(id));handedAtLand(id,"land_item_limit_reached");
        assertEquals("maxRepairsPerItem",latestEffect(id,"note"));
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
    @Test void staleReviewOfALandFixKeepsTheExistingRepairHandOff() throws Exception {
        String id = approved("autonomous-land-review-approve");
        openAt(HEAD, "unstable", "failure");
        land.drain();
        RunCommand.ExecuteWorkRun fix = dispatchedFix();
        pushed(id, fix, built(id, fix, FIXED));
        WorkGate gate = store.load(id).gate();
        assertEquals("review", gate.phase());
        addUnusedMapping();
        WorkItemTransitions.Outcome result = transitions.answer(gate.id(), gate.version(), "TEST-stale", true, null, "TEST-admin");
        assertEquals(409, result.status());
        assertEquals("policy_changed_requires_new_decision", result.reason());
        assertEquals("land_fix_stopped", result.item().reason());
        List<EventEnvelope> history = store.history(id);
        WorkItemEvent stopped = (WorkItemEvent) history.get(history.size() - 2).payload();
        assertEquals("GATE_SUPERSEDED", stopped.milestone());
        assertEquals("policy_changed_requires_new_decision", stopped.reason());
        assertEquals(gate.id(), stopped.gate().id());
        assertEquals("SUPERSEDED", stopped.gate().state());
        handedAtLand(id, "land_fix_stopped");
        assertNull(store.load(id).gate());
    }

    @Test void aBlockedReviewOfAFixIsHanded() throws Exception {
        String id=approved("autonomous-land-review-approve");openAt(HEAD,"unstable","failure");land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();pushed(id,fix,built(id,fix,FIXED));reviewGateAnswered(id);
        reviewedAt(id,FIXED,true);observer.advance(id);
        handedAtLand(id,"land_fix_review_blocked");
        assertEquals(1,fixes(id),"no attempt is spent on review findings");
        assertNull(store.load(id).gate());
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

}
