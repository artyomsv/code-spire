package dev.codespire.contract.work;

import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.worksource.*;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The decide table of the review fix loop (artyomsv/code-spire#623): the rewind from a blocking review, the skipped gates,
 * when a batch is over, and how a stop, a failure or a left finding hands the item over on the reviewed head.
 */
class WorkReviewFixDecisionTest {
    static final PullRequestRef PR=new PullRequestRef(42,"https://forge.example.test/TEST/42",false);
    static final String REVIEWED_HEAD="b".repeat(40);

    /** An item delivered at {@link #REVIEWED_HEAD}, at review with its attempt started, every phase in {@code mode}. */
    WorkItemEvent atReview(String mode) {
        EnumMap<WorkPolicy.Phase,String> modes=new EnumMap<>(WorkPolicy.Phase.class);
        for(WorkPolicy.Phase phase:WorkPolicy.Phase.values())modes.put(phase,mode);
        modes.put(WorkPolicy.Phase.DELIVER,"pr");modes.put(WorkPolicy.Phase.LAND,"approve");modes.put(WorkPolicy.Phase.REVIEW,"auto");
        WorkPolicy.Profile profile=new WorkPolicy.Profile(UUID.randomUUID(),"TEST-policy",1,1,modes,new WorkPolicyLimits(60,5,20,7200,2_000_000,40,Set.of()));
        WorkPolicy.Selection selection=new WorkPolicy.Selection(profile,profile.modes(),List.of(),"policy_selected",List.of(),profile,profile.limits());
        WorkItemEvent item=new WorkItemEvent("TEST-item",UUID.randomUUID(),UUID.randomUUID(),new WorkIssueLocation(new WorkIssueRef(WorkSourceType.GITHUB,"https://tracker.example.test","TEST-project","TEST-issue"),"TEST-42",URI.create("https://tracker.example.test/TEST-42")),
                1,1,profile,profile.modes(),new WorkItemEvent.Authority(UUID.randomUUID(),1,1,1),selection,"review","active","phase_started");
        WorkExecution execution=new WorkExecution("TEST-run",new WorkRunBinding("TEST-item",1,UUID.randomUUID(),"a".repeat(64)),REVIEWED_HEAD,null,null,PR,null);
        WorkProgress progress=WorkProgress.empty().start(UUID.randomUUID(),"build",Instant.EPOCH).finish(0,0,0).start(UUID.randomUUID(),"review",Instant.EPOCH).withExecution(execution);
        return item.decision(1,item.authority(),selection,"review","active","phase_started","PHASE_STARTED",null,progress);
    }
    WorkItemEvent before(WorkItemEvent item,String phase) {
        return item.decision(item.policyRevision(),item.authority(),item.policy(),phase,"awaiting_input","phase_completed","PHASE_COMPLETED",null,item.progress().reserve(false));
    }
    WorkItemEvent enter(WorkItemEvent item,WorkItemLifecycle.EntryMode mode) {
        return WorkItemLifecycle.enter(item,item,7,false,Instant.EPOCH,true,UUID.randomUUID(),mode);
    }
    WorkItemEvent gateOpened(WorkItemEvent item,String phase) {
        WorkGate gate=new WorkGate(UUID.randomUUID(),1,"OPEN",phase,item.generation(),5,1,item.authority(),REVIEWED_HEAD,Instant.EPOCH,Instant.EPOCH.plusSeconds(60),null,null,null,null);
        return item.decision(1,item.authority(),item.policy(),phase,"waiting_approval","approval_required","GATE_OPENED",gate,item.progress());
    }

    @Test void onlyExplicitDeliveryResumesTheOriginalRound() {
        var request = WorkReviewFixLifecycle.requested(atReview("auto"));
        var handed = WorkReviewFixLifecycle.handed(request, "review_fix_forge_refused", request.progress().execution());
        assertFalse(WorkReviewFixLifecycle.inProgress(List.of(request, handed)));
        var retry = handed.decision(1, handed.authority(), handed.policy(), "deliver", "active",
                WorkReviewFixLifecycle.PUSH_AGAIN, "PHASE_STARTED", null,
                handed.progress().start(UUID.randomUUID(), "deliver", Instant.EPOCH));
        var facts = List.of(request, handed, retry);
        assertTrue(WorkReviewFixLifecycle.inProgress(facts));
        assertSame(request, WorkReviewFixLifecycle.request(facts));
        assertEquals(WorkItemLifecycle.EntryMode.REVIEW_FIX, WorkStepLifecycle.entryMode(facts));
    }

    @Test void aReviewFixRewindsToBuildKeepingThePullRequest(){
        WorkItemEvent item=atReview("auto");WorkItemEvent next=WorkReviewFixLifecycle.requested(item);
        assertEquals("build",next.phase());assertEquals("awaiting_input",next.workflowStatus());assertEquals("review_fix_requested",next.reason());
        assertEquals(WorkReviewFixLifecycle.REVIEW_FIX_REQUESTED,next.milestone());assertNull(next.gate());assertFalse(next.progress().reserved());
        assertEquals(item.progress().execution(),next.progress().execution(),"the pull request survives the rewind");
        // The review attempt is the batch's id, and it is finished: the review of the pushed head starts another one.
        assertEquals(item.progress().attemptId(),next.progress().attemptId());
        assertEquals("completed",next.progress().attemptState());
    }
    @Test void onlyAnInterruptedBuildCanReclaimAnOpenBatch() {
        WorkItemEvent review = atReview("auto");
        WorkItemEvent request = WorkReviewFixLifecycle.requested(review);
        WorkItemEvent build = enter(request, WorkItemLifecycle.EntryMode.REVIEW_FIX);
        WorkItemEvent takeover = WorkItemLifecycle.state(build, "suspended", "human_takeover", "HUMAN_TAKEOVER",
                null, build.progress().reserve(false));
        List<WorkItemEvent> history = List.of(review, request, build, takeover);
        assertTrue(WorkReviewFixLifecycle.interruptedBuild(history));
        assertTrue(WorkReviewFixLifecycle.holdsPullRequest(history));
        assertTrue(WorkReviewFixLifecycle.stoppable(takeover, history));
        assertFalse(WorkReviewFixLifecycle.interruptedBuild(List.of(review, request, build)));
        assertFalse(WorkReviewFixLifecycle.interruptedBuild(List.of(review, takeover)));
    }

    @Test void onlyADeliveredReviewCanRequestAFix(){
        WorkItemEvent item=atReview("auto");
        assertThrows(IllegalStateException.class,()->WorkReviewFixLifecycle.requested(before(item,"land")));
        WorkItemEvent undelivered=item.decision(1,item.authority(),item.policy(),"review","active","phase_started","PHASE_STARTED",null,item.progress().withExecution(null));
        assertThrows(IllegalStateException.class,()->WorkReviewFixLifecycle.requested(undelivered));
    }
    @Test void theReviewFixSkipsBuildAndDeliverGatesButNeverVerify(){
        WorkItemEvent item=atReview("approve");
        WorkItemEvent build=enter(before(item,"build"),WorkItemLifecycle.EntryMode.REVIEW_FIX);
        assertEquals("active",build.workflowStatus());assertNull(build.gate());
        assertEquals(item.progress().execution(),build.progress().execution(),"the kept pull request rides the fix build");
        assertEquals("waiting_approval",enter(before(item,"build"),WorkItemLifecycle.EntryMode.ORDINARY).workflowStatus());
        WorkItemEvent verify=enter(before(item,"verify"),WorkItemLifecycle.EntryMode.REVIEW_FIX);
        assertEquals("waiting_approval",verify.workflowStatus());assertEquals("verify",verify.gate().phase());
    }
    @Test void bothFixesFixAPullRequestAndNothingElseDoes(){
        assertTrue(WorkItemLifecycle.EntryMode.LAND_FIX.fixesPullRequest());
        assertTrue(WorkItemLifecycle.EntryMode.REVIEW_FIX.fixesPullRequest());
        for(WorkItemLifecycle.EntryMode mode:List.of(WorkItemLifecycle.EntryMode.ORDINARY,WorkItemLifecycle.EntryMode.DRAFT,WorkItemLifecycle.EntryMode.STEP))
            assertFalse(mode.fixesPullRequest(),mode.name());
    }
    @Test void inProgressUntilTheReviewOfALaterHeadCompletes(){
        WorkItemEvent item=atReview("auto");WorkItemEvent requested=WorkReviewFixLifecycle.requested(item);
        assertFalse(WorkReviewFixLifecycle.inProgress(List.of(item)));
        assertTrue(WorkReviewFixLifecycle.inProgress(List.of(item,requested)));
        assertTrue(WorkReviewFixLifecycle.inProgress(List.of(item,requested,gateOpened(requested,"verify"))),"a verify gate is part of the batch");
        WorkItemEvent reviewing=requested.decision(1,requested.authority(),requested.policy(),"review","active","phase_started","PHASE_STARTED",null,requested.progress());
        assertTrue(WorkReviewFixLifecycle.inProgress(List.of(item,requested,reviewing)),"the review of the pushed head belongs to the batch");
        assertFalse(WorkReviewFixLifecycle.inProgress(List.of(item,requested,reviewing,before(reviewing,"review"))),"a completed review ends it");
        assertFalse(WorkReviewFixLifecycle.inProgress(List.of(item,requested,gateOpened(requested,"land"))));
        assertFalse(WorkReviewFixLifecycle.inProgress(List.of(item,requested,WorkItemLifecycle.pullRequestClosed(requested))));
        assertFalse(WorkReviewFixLifecycle.inProgress(List.of(item,requested,requested.readmit())));
        assertFalse(WorkReviewFixLifecycle.inProgress(List.of(item,requested,
                WorkReviewFixLifecycle.handed(requested,"review_fix_run_failed",item.progress().execution()))));
        // The review of the pushed head blocks again: a second batch is in progress.
        assertTrue(WorkReviewFixLifecycle.inProgress(List.of(item,requested,reviewing,WorkReviewFixLifecycle.requested(reviewing))));
    }
    @Test void aReviewFixTakesOverALandFixAndSpendsNoLandAttempt(){
        WorkItemEvent item=atReview("auto");
        WorkItemEvent landFix=item.decision(1,item.authority(),item.policy(),"build","awaiting_input","land_checks_failed","LAND_FIX_REQUESTED",null,item.progress());
        WorkItemEvent requested=WorkReviewFixLifecycle.requested(item);
        assertTrue(WorkItemLifecycle.landFixInProgress(List.of(item,landFix,item)));
        assertFalse(WorkItemLifecycle.landFixInProgress(List.of(item, landFix, WorkItemStop.ordinary(landFix))));
        assertFalse(WorkItemLifecycle.landFixInProgress(List.of(item,landFix,item,requested)),"the review fix ends the land fix");
        assertEquals(WorkItemLifecycle.EntryMode.REVIEW_FIX,WorkStepLifecycle.entryMode(List.of(item,landFix,item,requested)));
        assertEquals(WorkItemLifecycle.EntryMode.LAND_FIX,WorkStepLifecycle.entryMode(List.of(item,requested,landFix)),"a land fix after it ends it too");
        assertFalse(WorkItemLifecycle.LAND_FIX_COUNTED.contains(requested.reason()));
    }
    @Test void aHandOffWaitsAtReviewOnTheGivenExecution(){
        WorkItemEvent item=atReview("auto");
        WorkExecution reviewed=item.progress().execution();
        WorkItemEvent handed=WorkReviewFixLifecycle.handed(item,"review_fix_item_limit_reached",reviewed);
        assertEquals("review",handed.phase());assertEquals("awaiting_input",handed.workflowStatus());assertEquals("review_fix_item_limit_reached",handed.reason());
        assertEquals(WorkReviewFixLifecycle.REVIEW_FIX_HANDED,handed.milestone());assertNull(handed.gate());
        assertEquals(reviewed,handed.progress().execution());
        assertEquals("completed",handed.progress().attemptState(),"the review the limit stopped is finished");
        assertTrue(WorkReviewFixLifecycle.handedOver(handed));
        assertFalse(WorkReviewFixLifecycle.handedOver(item));
        assertThrows(IllegalArgumentException.class,()->WorkReviewFixLifecycle.handed(item,"review_blockers_open",reviewed));
        assertThrows(IllegalStateException.class,()->WorkReviewFixLifecycle.handed(item,"review_fix_run_failed",null));
    }
    /** {@code item}'s review blocked, its batch built on {@code head} and verifying. */
    List<WorkItemEvent> fixingOn(WorkItemEvent item,String head) {
        WorkItemEvent requested=WorkReviewFixLifecycle.requested(item);
        WorkItemEvent building=enter(before(requested,"build"),WorkItemLifecycle.EntryMode.REVIEW_FIX);
        WorkExecution built=new WorkExecution("TEST-fix-run",new WorkRunBinding("TEST-item",1,building.progress().attemptId(),"a".repeat(64)),head,null,null,PR,null);
        WorkItemEvent verifying=building.decision(1,building.authority(),building.policy(),"verify","active","phase_started","PHASE_STARTED",null,
                building.progress().finish(0,0,0).start(UUID.randomUUID(),"verify",Instant.EPOCH).withExecution(built));
        return List.of(item,requested,building,verifying);
    }
    @Test void directStopSupersedesOnlyAnOpenDecision() {
        WorkItemEvent waiting = gateOpened(atReview("auto"), "verify");
        WorkGate gate = waiting.gate();
        WorkGate superseded = WorkItemStop.ordinary(waiting).gate();
        assertEquals("SUPERSEDED", superseded.state());
        assertEquals(gate.version() + 1, superseded.version());
        assertEquals(gate.id(), superseded.id());
        WorkGate answered = gate.resolve("APPROVED", "TEST-operator", "TEST-key", "TEST-note");
        WorkItemEvent approved = WorkItemLifecycle.state(waiting, "active", "TEST-approved", "GATE_RESOLVED",
                answered, waiting.progress());
        assertEquals(answered, WorkItemStop.ordinary(approved).gate());
    }

    @Test void directStopEndsTheBatchWithoutHandingItBack() {
        List<WorkItemEvent> history = fixingOn(atReview("auto"), "c".repeat(40));
        WorkItemEvent stopped = WorkItemStop.ordinary(history.getLast());
        assertNull(WorkReviewFixLifecycle.stopped(history, stopped, execution -> false));
        assertEquals("stopped", stopped.workflowStatus());
        assertFalse(stopped.progress().reserved());
        assertEquals(history.getLast().progress().execution(), stopped.progress().execution());
    }
    @Test void aStopDuringAReviewFixIsHandedOnTheReviewedHead(){
        WorkItemEvent item=atReview("auto");List<WorkItemEvent> history=fixingOn(item,"c".repeat(40));WorkItemEvent verifying=history.getLast();
        WorkItemEvent stopped=WorkItemLifecycle.state(verifying,"stopped","verify_stopped_by_operator","GATE_RESOLVED",null,verifying.progress().reserve(false));
        WorkItemEvent handed=WorkReviewFixLifecycle.stopped(history,stopped,execution->false);
        assertNotNull(handed);
        assertEquals("review",handed.phase());assertEquals("review_fix_stopped",handed.reason());
        assertEquals(item.progress().execution(),handed.progress().execution(),"the reviewed head, never the batch's unpushed or unreviewed one");
        assertEquals(1,handed.progress().repairs(),"the batch's repair still counts");assertEquals(verifying.progress().runs(),handed.progress().runs());
        assertNull(WorkItemLifecycle.landFixStopped(history,stopped),"a review fix is not a land fix");
    }
    @Test void onlyAStopInsideAReviewFixIsHanded(){
        WorkItemEvent item=atReview("auto");List<WorkItemEvent> history=fixingOn(item,"c".repeat(40));WorkItemEvent verifying=history.getLast();
        assertNull(WorkReviewFixLifecycle.stopped(List.of(item),WorkItemLifecycle.state(verifying,"stopped","policy_cap_reached","WORK_ITEM_REFUSED",null,verifying.progress()),execution->false));
        assertNull(WorkReviewFixLifecycle.stopped(history,WorkItemLifecycle.pullRequestClosed(verifying),execution->false),"a closed pull request ends the batch itself");
        assertNull(WorkReviewFixLifecycle.stopped(history,verifying,execution->false),"a batch still running");
        for(List<String> stop:List.of(List.of("stopped","policy_cap_reached"),List.of("failed","phase_failed"),List.of("awaiting_input","run_usage_unknown")))
            assertEquals("review_fix_stopped",WorkReviewFixLifecycle.stopped(history,
                    WorkItemLifecycle.state(verifying,stop.get(0),stop.get(1),"WORK_ITEM_REFUSED",null,verifying.progress()),execution->false).reason(),stop.toString());
    }
    /** A push delivery confirmed is published before the item reaches review: a stop in deliver keeps the pushed head. */
    @Test void aStopAfterAConfirmedPushKeepsThePushedHead(){
        WorkItemEvent item=atReview("auto");List<WorkItemEvent> history=fixingOn(item,"c".repeat(40));WorkItemEvent verifying=history.getLast();
        WorkItemEvent delivering=WorkItemLifecycle.state(verifying,"stopped","policy_changed_before_delivery","WORK_ITEM_REFUSED",null,verifying.progress());
        delivering=delivering.decision(1,delivering.authority(),delivering.policy(),"deliver","stopped","policy_changed_before_delivery","WORK_ITEM_REFUSED",null,delivering.progress());
        assertEquals("c".repeat(40),WorkReviewFixLifecycle.stopped(history,delivering,execution->true).progress().execution().head());
        assertEquals(REVIEWED_HEAD,WorkReviewFixLifecycle.stopped(history,delivering,execution->false).progress().execution().head());
    }
    /** Once the fix's head was pushed and the item reviews it, a stop keeps that head: it is what the pull request holds. */
    @Test void aStopAfterTheFixWasPublishedKeepsItsHead(){
        WorkItemEvent item=atReview("auto");List<WorkItemEvent> fixing=fixingOn(item,"c".repeat(40));WorkItemEvent verifying=fixing.getLast();
        WorkItemEvent reviewing=verifying.decision(1,verifying.authority(),verifying.policy(),"review","active","phase_started","PHASE_STARTED",null,
                verifying.progress().finish(0,0,0).start(UUID.randomUUID(),"review",Instant.EPOCH));
        List<WorkItemEvent> history=new ArrayList<>(fixing);history.add(reviewing);
        WorkItemEvent handed=WorkReviewFixLifecycle.stopped(history,WorkItemLifecycle.state(reviewing,"stopped","policy_cap_reached","WORK_ITEM_REFUSED",null,reviewing.progress()),execution->false);
        assertEquals("c".repeat(40),handed.progress().execution().head(),"the pushed head, not the one the batch started from");
    }
    @Test void explicitStopEndsAnActiveReviewFixWithoutHandOff() {
        var history = fixingOn(atReview("auto"), "c".repeat(40));
        var stopped = WorkReviewFixLifecycle.stoppedByOperator(history.getLast(), history);
        assertTrue(WorkItemStop.byOperator(stopped));
        assertEquals("review_fix_stopped_by_operator", stopped.reason());
        assertNull(WorkReviewFixLifecycle.stopped(history, stopped, execution -> false));
    }
    @Test void stopEndsAHandedOverOrTakenOverReviewFix(){
        WorkItemEvent item=atReview("auto");List<WorkItemEvent> history=fixingOn(item,"c".repeat(40));
        WorkItemEvent handed=WorkReviewFixLifecycle.handed(history.getLast(),"review_fix_run_failed",item.progress().execution());
        assertTrue(WorkReviewFixLifecycle.stoppable(handed,List.of(item,handed)));
        WorkItemEvent stopped=WorkReviewFixLifecycle.stoppedByOperator(handed,List.of(item,handed));
        assertEquals("stopped",stopped.workflowStatus());assertEquals("review_fix_stopped_by_operator",stopped.reason());
        assertEquals(WorkReviewFixLifecycle.REVIEW_FIX_STOPPED,stopped.milestone());assertTrue(WorkReviewFixLifecycle.ends(stopped));
        WorkItemEvent suspended=WorkItemLifecycle.state(history.getLast(),"suspended","human_takeover","HUMAN_TAKEOVER",null,history.getLast().progress());
        List<WorkItemEvent> takenOver=new ArrayList<>(history);takenOver.add(suspended);
        assertTrue(WorkReviewFixLifecycle.inProgress(takenOver),"a takeover leaves the pull request open");
        assertFalse(WorkReviewFixLifecycle.interruptedBuild(takenOver), "verify is not a build");
        assertTrue(WorkReviewFixLifecycle.stoppable(suspended,takenOver));
        assertFalse(WorkReviewFixLifecycle.stoppable(item,List.of(item)));
        // A recheck that leaves the handed head at review keeps Stop, and a takeover after a hand-off keeps the hold.
        WorkItemEvent rechecked=WorkItemLifecycle.state(handed,"active","review_blockers_open","REVIEW_WAITING",null,handed.progress());
        assertTrue(WorkReviewFixLifecycle.stoppable(rechecked,List.of(item,handed,rechecked)));
        WorkItemEvent takenAfter=WorkItemLifecycle.state(handed,"suspended","human_takeover","HUMAN_TAKEOVER",null,handed.progress());
        assertTrue(WorkReviewFixLifecycle.holdsPullRequest(List.of(item,handed,takenAfter)));
        assertTrue(WorkReviewFixLifecycle.stoppable(takenAfter,List.of(item,handed,takenAfter)));
        assertFalse(WorkReviewFixLifecycle.holdsPullRequest(List.of(item,handed,stopped)),"Stop releases it");
        assertThrows(IllegalStateException.class,()->WorkReviewFixLifecycle.stoppedByOperator(item,List.of(item)));
    }
    @Test void theLatestRequestOfThisGenerationIsTheBatch(){
        WorkItemEvent item=atReview("auto");WorkItemEvent first=WorkReviewFixLifecycle.requested(item);
        assertNull(WorkReviewFixLifecycle.request(List.of(item)));
        assertSame(first,WorkReviewFixLifecycle.request(List.of(item,first)));
        WorkItemEvent second=WorkReviewFixLifecycle.requested(item.decision(1,item.authority(),item.policy(),"review","active","phase_started","PHASE_STARTED",null,
                first.progress().start(UUID.randomUUID(),"review",Instant.EPOCH)));
        assertSame(second,WorkReviewFixLifecycle.request(List.of(item,first,second)));
        assertNotEquals(first.progress().attemptId(),second.progress().attemptId(),"each batch answers its own review attempt");
    }

    @Test void checkHandOffsKeepTheDeliveredExecutionAndAllowStop() {
        WorkItemEvent item = atReview("auto");
        for (String reason : List.of("review_fix_checks_insufficient", "review_fix_checks_unlocated", "review_fix_checks_external", "review_fix_checks_rerun_refused", "review_fix_checks_not_restarted", "review_fix_checks_left",
                "review_fix_checks_unreported", "review_fix_already_made")) {
            var hand = WorkReviewFixLifecycle.handed(item, reason, item.progress().execution());
            assertTrue(WorkReviewFixLifecycle.handedOver(hand));
            assertEquals(item.progress().execution(), hand.progress().execution());
            assertEquals(item.progress().runs(), hand.progress().runs());
            assertEquals(item.progress().repairs(), hand.progress().repairs());
            assertEquals("stopped", WorkReviewFixLifecycle.stoppedByOperator(hand, List.of(item, hand)).workflowStatus());
        }
    }
}
