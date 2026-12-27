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
class WorkLandFixRecoveryIT extends WorkLandFixFixture {
    // Automatic refusals still go through decide(), which hands the fix over; these two reach the gate-expiry and the transition sites.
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
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans = {false, true})
    void aFixWhosePushFailsIsHanded(boolean resumed) throws Exception {
        String id=approved();openAt(HEAD,"unstable","failure");land.drain();
        if (resumed) resumeFix(id, MOVED, dispatchedFix());
        RunCommand.ExecuteWorkRun fix=dispatchedFix();UUID attempt=built(id,fix,FIXED);
        delivery.advance(attempt);
        assertEquals(resumed ? MOVED : HEAD, publications.getLast().permit().expectedRemoteHead());
        if (resumed) tip(id, "6".repeat(40)); // Worker reports the lost lease as a failed push.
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
