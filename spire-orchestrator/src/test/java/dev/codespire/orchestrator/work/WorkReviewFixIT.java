package dev.codespire.orchestrator.work;

import dev.codespire.contract.command.RunCommand;
import dev.codespire.contract.event.*;
import dev.codespire.contract.review.*;
import dev.codespire.contract.scm.RepoRef;
import dev.codespire.contract.work.*;
import dev.codespire.orchestrator.factory.*;
import dev.codespire.orchestrator.readmodel.ReviewProjection;
import io.quarkus.test.junit.QuarkusMock;
import io.quarkus.test.junit.QuarkusTest;
import io.quarkus.test.security.TestSecurity;
import jakarta.inject.Inject;
import org.junit.jupiter.api.*;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The review fix loop (artyomsv/code-spire#623): with Review auto, a review that holds a factory pull request is fixed by
 * one run on the same branch, verified, pushed with the reviewed head as the lease, and reviewed again, until the
 * repository's rule finds nothing blocking, an item limit is reached, or the fixer leaves a blocking finding. The observer,
 * the decider, the assembly, the dispatcher, verify, delivery and the review read model are production; GitHub is
 * WireMock and the run worker is the bus.
 */
@QuarkusTest
@TestSecurity(user="TEST-review-fix-admin",roles="spire-admin")
class WorkReviewFixIT extends WorkReviewFixFixture {
    @Inject WorkActivityConsumer consumer;

    @ParameterizedTest @EnumSource(FactoryActivity.Action.class)
    void botLeavesReviewEligibleForItsOriginalFix(FactoryActivity.Action action) throws Exception {
        String id=delivered(61);
        reviewedAt(id,HEAD,blocker("TEST factory blocker"));
        var activity=new FactoryActivity(this,consumer,id);
        var before=store.load(id);
        int size=store.history(id).size();
        activity.replay(activity.delivery(action,true,1));
        activity.receipts(1,"ignored_bot");
        assertEquals(size,store.history(id).size());
        assertEquals("active",store.load(id).workflowStatus());
        assertEquals(before.progress(),store.load(id).progress());
        assertOriginalFix(id);
    }

    private void assertOriginalFix(String id) {
        observer.advance(id);
        var fix=dispatchedFix();
        assertFalse(fix.execution().prompt().contains(FactoryActivity.EXTERNAL));
        var targets=fixResource.get(id).rounds().getFirst().targets();
        assertEquals(List.of("TEST factory blocker"),targets.stream().map(WorkReviewFixPrompt.Target::message).toList());
    }

    @ParameterizedTest @EnumSource(FactoryActivity.Action.class)
    void humanSuspendsReviewBeforeAnyFix(FactoryActivity.Action action) throws Exception {
        String id=delivered(61);
        reviewedAt(id,HEAD,blocker("TEST factory blocker"));
        var activity=new FactoryActivity(this,consumer,id);
        activity.replay(activity.delivery(action,false,1));
        activity.receipts(1,"suspended");
        assertSuspendedReview(id);
    }

    private void assertSuspendedReview(String id) throws Exception {
        observer.advance(id);
        var item=store.load(id);
        assertEquals("suspended",item.workflowStatus());
        assertEquals("human_takeover",item.reason());
        assertEquals("900123",item.control().operator());
        assertFalse(item.progress().reserved());
        assertEquals(1,store.history(id).stream()
                .filter(e->"HUMAN_TAKEOVER".equals(((WorkItemEvent)e.payload()).milestone())).count());
        assertEquals(0,count("SELECT count(*) FROM work_review_fix WHERE work_item_id=?",id));
    }

    @ParameterizedTest @ValueSource(booleans={false,true})
    void scanningReviewAndTwoInlineCommentsLeaveTheNextDecisionToTheHumanOrReviewLoop(boolean human) throws Exception {
        String id=delivered(61);
        reviewedAt(id,HEAD,blocker("TEST factory blocker"));
        var activity=new FactoryActivity(this,consumer,id);
        var before=store.load(id);
        int size=store.history(id).size();
        var sequence=List.of(activity.delivery(FactoryActivity.Action.REVIEW,true,1),
                activity.delivery(FactoryActivity.Action.INLINE,true,2),activity.delivery(FactoryActivity.Action.INLINE,true,3));
        for(String payload:sequence)activity.replay(payload);
        activity.receipts(3,"ignored_bot");
        assertEquals(size,store.history(id).size());
        assertEquals("active",store.load(id).workflowStatus());
        assertEquals(before.progress(),store.load(id).progress());
        if(human) {
            activity.replay(activity.delivery(FactoryActivity.Action.CONVERSATION,false,4));
            for(String payload:sequence)consumer.on(payload);
            assertSuspendedReview(id);
        } else {
            assertOriginalFix(id);
        }
    }

    /**
     * Two blocking rounds, then a review with only a lesser finding open: each round is one batch from the head its review
     * held, pushed to the same branch with that head as the lease, and the loop ends at the land gate on the last head.
     */
    @Test void eachBlockingRoundIsOneBatchAndTheLoopEndsAtLandWhenNothingBlocks() throws Exception {
        String id=delivered(61);String branch=heldCommands.getFirst().execution().branch();
        RunCommand.ExecuteWorkRun fix=firstBatch(id);
        assertEquals(branch,fix.execution().branch(),"the batch pushes to the item branch");
        assertEquals(HEAD,fix.execution().baseCommit(),"from the head the review held");
        assertTrue(fix.execution().pushesToAnExistingBranch());
        String prompt=fix.execution().prompt();
        assertTrue(prompt.contains(WorkReviewFixPrompt.TARGETS_LABEL));
        assertFalse(prompt.contains("[blocking check]"));
        assertTrue(prompt.contains("TEST unresolved blocker"),"the blocking finding is a target");
        assertTrue(prompt.contains("TEST lesser finding"),"a finding below the block level is fixed too: no person is left with it");
        assertTrue(prompt.indexOf("TEST unresolved blocker")<prompt.indexOf("TEST lesser finding"),"the blocking finding first");
        assertTrue(reviewFixes.fixing(review),"the loop owns the pull request while it fixes");
        assertTrue(fixDispatch.ownedByFactory(review),"a person's /fix recorded now is withdrawn");

        RunCommand.PublishWorkRun permit=pushed(id,fix,built(id,fix,FIXED));
        assertEquals(HEAD,permit.permit().expectedRemoteHead(),"the push holds the lease on the reviewed head");
        assertEquals(FIXED,permit.permit().head());
        assertEquals("review",store.load(id).phase());assertEquals(FIXED,store.load(id).progress().execution().head());

        // Round 2: the same finding is still open on the fixed head, so a second batch starts from it.
        reviewedAt(id,FIXED,blocker("TEST unresolved blocker"));observer.advance(id);
        assertEquals("done",batchColumn(id,1,"state"));assertEquals(FIXED,batchColumn(id,1,"fixed_head"));assertEquals("1",batchColumn(id,1,"still_open"));
        RunCommand.ExecuteWorkRun again=dispatchedFix();
        assertEquals(FIXED,pushed(id,again,built(id,again,SECOND)).permit().expectedRemoteHead());

        // Round 3: only a lesser finding is open, so nothing blocks: the item reaches land on the last head.
        reviewedAt(id,SECOND,minor("TEST lesser finding"));observer.advance(id);
        WorkItemEvent item=store.load(id);
        assertEquals("land",item.phase());assertEquals("waiting_approval",item.workflowStatus(),item.reason());
        assertEquals(SECOND,item.gate().artifact(),"the land gate is on the head the last review saw");
        assertEquals("done",batchColumn(id,2,"state"));assertEquals("0",batchColumn(id,2,"still_open"));
        assertFalse(reviewFixes.fixing(review));

        List<WorkReviewFixResource.Round> journey=fixResource.get(id).rounds();
        assertEquals(List.of(HEAD,FIXED),journey.stream().map(WorkReviewFixResource.Round::reviewedHead).toList());
        assertEquals(List.of(fix.runId(),again.runId()),journey.stream().map(WorkReviewFixResource.Round::runId).toList(),"each batch's own run");
        assertEquals("PASSED",journey.getFirst().verification());
        assertEquals(2,count("SELECT count(*) FROM factory_run WHERE work_item_id=? AND run_id<>?",id,heldCommands.getFirst().runId()),"one run per round");
    }

    /** A Recheck observes the review of a head fixed once already: no second batch, no second run, a person decides. */
    @Test void aRecheckOfAHandedHeadMakesNoSecondBatch() throws Exception {
        String id=handedAfterAFailedRun();int dispatched=heldCommands.size();
        assertEquals(200,transitions.resume(id,store.history(id).size(),false).status());
        observer.advance(id);observer.advance(id);
        assertEquals("review",store.load(id).phase());assertEquals("review_blockers_open",store.load(id).reason());
        assertEquals(1,count("SELECT count(*) FROM work_review_fix WHERE work_item_id=?",id));
        assertEquals(1,store.history(id).stream().filter(event->WorkReviewFixLifecycle.REVIEW_FIX_REQUESTED.equals(((WorkItemEvent)event.payload()).milestone())).count());
        dispatcher.drain();assertEquals(dispatched,heldCommands.size(),"no second run");
        assertTrue(fixResource.get(id).stoppable(),"the pull request is still held, so Stop stays");
        assertEquals(200,stop(id).status());stoppedByTheOperator(id);
    }

    /** The item's run limit ends the loop; a Recheck at the same limit hands over again with no second row for the head. */
    @Test void anItemLimitEndsTheLoop() throws Exception {
        String id=delivered(61,"autonomous-two-runs");
        RunCommand.ExecuteWorkRun fix=firstBatch(id);pushed(id,fix,built(id,fix,FIXED));
        reviewedAt(id,FIXED,blocker("TEST still unresolved"));observer.advance(id);
        handedAtReview(id,"review_fix_item_limit_reached",FIXED);
        assertEquals("handed",batchColumn(id,2,"state"));assertEquals("maxRunsPerItem",batchColumn(id,2,"note"));
        int dispatched=heldCommands.size();dispatcher.drain();assertEquals(dispatched,heldCommands.size(),"nothing is dispatched beyond the limit");
        assertFalse(reviewFixes.fixing(review),"a person's /fix is answered again");
        assertEquals(200,transitions.resume(id,store.history(id).size(),false).status());observer.advance(id);
        handedAtReview(id,"review_fix_item_limit_reached",FIXED);
        assertEquals(2,count("SELECT count(*) FROM work_review_fix WHERE work_item_id=?",id),"the limit's row is asked again, not added");
    }

    /** Option A: a blocking finding the fixer leaves hands the item over; nothing is verified or pushed. */
    @Test void aLeftFindingHandsTheItemOverAndPublishesNothing() throws Exception {
        String id=delivered(61);RunCommand.ExecuteWorkRun fix=firstBatch(id);
        int verifiesBefore=verifies.size();int publicationsBefore=publications.size();
        saga.on(new RunResult.RunWorkReady(fix.runId(),fix.work(),FIXED,List.of("TEST-file"),Map.of("INPUT",7L),9)
                .withStepSummary(new StepSummary(List.of(),List.of(),List.of("LEFT T1: TEST the reviewer misread the caller"))));
        handedAtReview(id,"review_fix_findings_left",HEAD);
        assertEquals(verifiesBefore,verifies.size(),"nothing is verified");
        assertEquals(publicationsBefore,publications.size(),"nothing is pushed");
        assertEquals("handed",batchColumn(id,1,"state"));
        assertEquals(List.of(new WorkReviewFixPrompt.Left(1,"TEST the reviewer misread the caller")),fixResource.get(id).rounds().getFirst().left());
        assertEquals(2,store.load(id).progress().runs(),"the batch's run is charged");
    }

    /** A lesser finding the fixer leaves asks nobody: the rest is verified and pushed, and the next review sees it again. */
    @Test void aLeftLesserFindingDoesNotStopTheLoop() throws Exception {
        String id=delivered(61);RunCommand.ExecuteWorkRun fix=firstBatch(id);
        saga.on(new RunResult.RunWorkReady(fix.runId(),fix.work(),FIXED,List.of("TEST-file"),Map.of("INPUT",7L),9)
                .withStepSummary(new StepSummary(List.of(),List.of(),List.of("LEFT T2: TEST the lesser finding is a matter of taste"))));
        UUID attempt=verifyPassed(id);
        assertEquals("fixing",batchColumn(id,1,"state"),"no hand-off");
        assertEquals(List.of(new WorkReviewFixPrompt.Left(2,"TEST the lesser finding is a matter of taste")),fixResource.get(id).rounds().getFirst().left());
        delivery.advance(attempt);
        assertEquals(HEAD,publications.getLast().permit().expectedRemoteHead(),"the rest of the fix is pushed");
    }

    /**
     * A run that fails hands the item over instead of retrying the same head; readmit is refused, since the pull request
     * is still open, and Stop ends the item.
     */
    @Test void aFailedFixRunHandsTheItemOverAndStopEndsIt() throws Exception {
        String id=handedAfterAFailedRun();
        assertEquals("handed",batchColumn(id,1,"state"));assertEquals("review_fix_run_failed",batchColumn(id,1,"reason"));
        var refused=transitions.resume(id,store.history(id).size(),true);
        assertEquals(409,refused.status());assertEquals("readmission_review_fix_pending",refused.reason());
        assertTrue(fixResource.get(id).stoppable());
        assertEquals(200,stop(id).status());stoppedByTheOperator(id);
        assertFalse(fixResource.get(id).stoppable());
    }

    /** A person's /fix while the loop owns the pull request is refused with a reason, and queued nowhere. */
    @Test void aPersonsFixWaitsWhileTheFactoryFixes() throws Exception {
        String id=delivered(61);firstBatch(id);
        RepoRef repo=sources.get(source).orElseThrow().repository();
        var refused=assertInstanceOf(FixDispatch.Refused.class,fixDispatch.plan(review,"TEST-thread",repo));
        assertTrue(refused.why().contains("the factory is fixing"),refused.why());
    }

    /**
     * A person's /fix recorded first makes the loop wait without a batch; once it has pushed, the pull request holds a head
     * nobody verified, so the item goes to the operator rather than waiting for ever.
     */
    @Test void aPersonsFixThatPushedHandsTheItemOver() throws Exception {
        String id=delivered(61);
        reviewedAt(id,HEAD,blocker("TEST unresolved blocker"));
        String fixRun=queueManualFix();
        observer.advance(id);
        assertEquals("review",store.load(id).phase());assertEquals(WorkReviewFixes.MANUAL_FIX_RUNNING,store.load(id).reason());
        assertEquals(0,count("SELECT count(*) FROM work_review_fix WHERE work_item_id=?",id),"no batch beside a person's run");
        runEnded(fixRun,"succeeded");reviewedAt(id,SECOND,blocker("TEST unresolved blocker"));observer.advance(id);
        handedAtReview(id,"review_fix_manual_fix_pushed",HEAD);
        assertEquals(200,stop(id).status());stoppedByTheOperator(id);
    }

    /**
     * The factory's own push and the reviewer's activity are machine activity; a person's push takes the item over. While
     * the fix's run may still push, the loop keeps the pull request; resume is refused and Stop ends the item.
     */
    @Test void onlyAPersonTakesTheLoopOver() throws Exception {
        factoryIdentity(FACTORY_ID);
        String id=delivered(61);RunCommand.ExecuteWorkRun fix=firstBatch(id);
        control.suspend(id,"scm","TEST-factory-push-"+UUID.randomUUID(),FACTORY_ID,FIXED);
        assertNotEquals("suspended",store.load(id).workflowStatus(),"the factory's own push is no takeover");
        control.suspend(id,"scm","TEST-person-push-"+UUID.randomUUID(),"900123",FIXED);
        assertEquals("suspended",store.load(id).workflowStatus());assertEquals("human_takeover",store.load(id).reason());
        assertEquals("handed",batchColumn(id,1,"state"));assertEquals("human_takeover",batchColumn(id,1,"reason"));
        assertTrue(reviewFixes.fixing(review),"the fix's run may still push, so a person's /fix still waits");
        runEnded(fix.runId(),"cancelled");
        assertFalse(reviewFixes.fixing(review),"once it cannot, the person who took the pull request over may /fix it");
        var refused=transitions.resumeControlled(id,store.history(id).size(),transitions.observe(store.load(id)),"TEST-operator","TEST-note",FIXED);
        assertEquals(409,refused.status());assertEquals("readmission_review_fix_pending",refused.reason());
        assertTrue(fixResource.get(id).stoppable());
        assertEquals(200,stop(id).status());stoppedByTheOperator(id);
    }

    /** A close, a merge, a land fix or a readmission ends the batch with the item: the loop no longer owns the pull request. */
    @Test void aClosedPullRequestEndsTheBatch() throws Exception {
        String id=delivered(61);firstBatch(id);
        WorkItemEvent item=store.load(id);
        try(var c=dataSource.getConnection()) {
            WorkReviewFixRows.endedBy(c,WorkItemLifecycle.state(item,"stopped","pr_closed_by_human","PULL_REQUEST_CLOSED",null,item.progress()));
        }
        assertEquals("ended",batchColumn(id,1,"state"));assertEquals("pr_closed_by_human",batchColumn(id,1,"reason"));
    }

    /**
     * Review auto: the blocked review of a land fix starts a review fix on the fix's head. It ends the land fix, spends no
     * land attempt, and the review fix's run clones the fix's reviewed head, not the head land approved.
     */
    @Test void aBlockedReviewOfALandFixStartsAReviewFix() throws Exception {
        String id=approved();String branch=heldCommands.getFirst().execution().branch();openAt(HEAD,"unstable","failure");land.drain();
        RunCommand.ExecuteWorkRun fix=dispatchedFix();pushed(id,fix,built(id,fix,FIXED));
        reviewedAt(id,FIXED,blocker("TEST unresolved blocker"));observer.advance(id);
        WorkItemEvent item=store.load(id);
        assertEquals("build",item.phase());assertEquals("active",item.workflowStatus(),item.reason());
        assertEquals(1,fixes(id),"no land attempt is spent on review findings");
        assertFalse(WorkItemLifecycle.landFixInProgress(WorkItemTransitions.facts(store.history(id))),"the review fix ends the land fix");
        RunCommand.ExecuteWorkRun reviewFix=dispatchedFix();
        assertEquals(branch,reviewFix.execution().branch());assertEquals(FIXED,reviewFix.execution().baseCommit(),"from the head the review held");
    }

    /** A batch is made from the posted review the observer saw: a re-run of the head that started since is never taken for it. */
    @Test void aReRunOfTheReviewedHeadIsNotTakenForItsPostedReview() throws Exception {
        String id=delivered(61);reviewedAt(id,HEAD,blocker("TEST unresolved blocker"));
        String token=runToken();reviews.markRerunStarted(review,2);
        var rule=dev.codespire.orchestrator.repository.BlockingRule.at(dev.codespire.orchestrator.repository.BlockApprovalAt.BLOCKER);
        var refused=fixes.request(new WorkReviewFixes.Request(store.load(id),review,rule,token));
        assertEquals(409,refused.status());assertEquals("review_changed",refused.reason());
        assertEquals(0,count("SELECT count(*) FROM work_review_fix WHERE work_item_id=?",id));
    }

    /** A person who pushes after a hand-off takes over a pull request that is still open: resume is refused, Stop ends it. */
    @Test void aTakeoverAfterAHandOffKeepsThePullRequestHeld() throws Exception {
        factoryIdentity(FACTORY_ID);
        String id=handedAfterAFailedRun();
        control.suspend(id,"scm","TEST-person-push-"+UUID.randomUUID(),"900123",FIXED);
        assertEquals("suspended",store.load(id).workflowStatus());
        var refused=transitions.resumeControlled(id,store.history(id).size(),transitions.observe(store.load(id)),"TEST-operator","TEST-note",FIXED);
        assertEquals(409,refused.status());assertEquals("readmission_review_fix_pending",refused.reason());
        assertTrue(fixResource.get(id).stoppable());
        assertEquals(200,stop(id).status());stoppedByTheOperator(id);
    }

    /** The wait for a person's /fix is kept in the item's history: a re-review that changes the wait reason keeps it. */
    @Test void aWaitForAPersonsFixSurvivesAnotherWaitReason() throws Exception {
        String id=delivered(61);reviewedAt(id,HEAD,blocker("TEST unresolved blocker"));
        String fixRun=queueManualFix();observer.advance(id);
        assertEquals(WorkReviewFixes.MANUAL_FIX_RUNNING,store.load(id).reason());
        reviews.markRerunStarted(review,2);observer.advance(id);
        assertEquals("review_in_progress",store.load(id).reason());
        runEnded(fixRun,"succeeded");reviewedAt(id,SECOND,blocker("TEST unresolved blocker"));observer.advance(id);
        handedAtReview(id,"review_fix_manual_fix_pushed",HEAD);
    }

    /** A person's /fix recorded queued and never started is withdrawn after 30 minutes, so the loop does not wait for ever. */
    @Test void aFixQueuedAndNeverStartedIsWithdrawn() throws Exception {
        String id=delivered(61);reviewedAt(id,HEAD,blocker("TEST unresolved blocker"));
        String fixRun=queueManualFix();queuedSince(fixRun,29);observer.advance(id);
        assertEquals(WorkReviewFixes.MANUAL_FIX_RUNNING,store.load(id).reason(),"a recent one is waited for");
        queuedSince(fixRun,31);observer.advance(id);
        assertEquals("build",store.load(id).phase(),store.load(id).reason());
        assertEquals("failed",runs.find(fixRun).orElseThrow().status());
    }

    /** A confirmed push stays evidence after its delivery is refused: a stop then keeps the pushed head. */
    @Test void aPushStaysPushedAfterItsDeliveryIsRefused() throws Exception {
        String id=delivered(61);RunCommand.ExecuteWorkRun fix=firstBatch(id);UUID attempt=built(id,fix,FIXED);
        WorkExecution built=store.load(id).progress().execution();
        try(var c=dataSource.getConnection()){assertFalse(WorkReviewFixRows.pushed(c,built),"held, not pushed");}
        pushed(id,fix,attempt);
        try(var c=dataSource.getConnection();var ps=c.prepareStatement("UPDATE work_delivery_effect SET state='refused',reason='TEST-refused' WHERE attempt_id=?")) {
            ps.setObject(1,attempt);ps.executeUpdate();
            assertTrue(WorkReviewFixRows.pushed(c,built),"the run's own push is the evidence");
        }
    }
}
