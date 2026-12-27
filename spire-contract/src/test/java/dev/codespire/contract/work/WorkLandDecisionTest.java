package dev.codespire.contract.work;

import dev.codespire.contract.scm.PullRequestRef;
import dev.codespire.worksource.*;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

/** The decide table for the facts land records (M4 land, spec §7.3, §7.6, §7.8, §7.9). */
class WorkLandDecisionTest {
    static final PullRequestRef PR=new PullRequestRef(42,"https://forge.example.test/TEST/42",false);
    WorkLanding landing(long number){return new WorkLanding(new PullRequestRef(number,"https://forge.example.test/TEST/"+number,false),"c".repeat(40),"squash",WorkLanding.FACTORY,Instant.EPOCH);}
    WorkItemEvent atLand(String land,long generation) {
        var modes=new EnumMap<WorkPolicy.Phase,String>(WorkPolicy.Phase.class);
        for(WorkPolicy.Phase phase:WorkPolicy.Phase.values())modes.put(phase,"auto");
        modes.put(WorkPolicy.Phase.DELIVER,"pr");modes.put(WorkPolicy.Phase.LAND,land);
        var profile=new WorkPolicy.Profile(UUID.randomUUID(),"TEST-policy",1,1,modes,new WorkPolicyLimits(60,5,20,7200,2_000_000,40,Set.of()));
        var selection=new WorkPolicy.Selection(profile,profile.modes(),List.of(),"policy_selected",List.of(),profile,profile.limits());
        var item=new WorkItemEvent("TEST-item",UUID.randomUUID(),UUID.randomUUID(),new WorkIssueLocation(new WorkIssueRef(WorkSourceType.GITHUB,"https://tracker.example.test","TEST-project","TEST-issue"),"TEST-42",URI.create("https://tracker.example.test/TEST-42")),
                generation,1,profile,profile.modes(),new WorkItemEvent.Authority(UUID.randomUUID(),1,1,1),selection,"land","active","phase_started");
        var execution=new WorkExecution("TEST-run",new WorkRunBinding("TEST-item",generation,UUID.randomUUID(),"a".repeat(64)),"b".repeat(40),null,null,PR,"TEST-review");
        var progress=WorkProgress.empty().start(UUID.randomUUID(),"land",Instant.EPOCH).withExecution(execution);
        return item.decision(1,item.authority(),selection,"land","active","phase_started","PHASE_STARTED",null,progress);
    }
    @Test void continuedLandNeedsANewGateEvenUnderAutomaticPolicy() {
        for (String mode : List.of("approve", "auto_if_green", "off")) {
            var item = atLand(mode, 1);
            UUID decision = UUID.randomUUID();
            var next = WorkItemLifecycle.enter(item, item, 7, false, Instant.EPOCH, true, decision,
                    WorkItemLifecycle.EntryMode.CONTINUED_LAND);
            if ("off".equals(mode)) {
                assertEquals("land_off", next.reason());
                assertNull(next.gate());
            } else {
                assertEquals("waiting_approval", next.workflowStatus());
                assertEquals(decision, next.gate().id());
                assertEquals(item.progress().execution().head(), next.gate().artifact());
            }
        }
    }

    @Test void landedCompletesTheItem(){
        var item=atLand("approve",1);var next=WorkItemLifecycle.landed(item,landing(42));
        assertEquals("complete",next.phase());assertEquals("completed",next.workflowStatus());assertEquals("landed",next.reason());
        assertEquals("WORK_ITEM_LANDED",next.milestone());assertFalse(next.progress().reserved());
        assertEquals("completed",next.progress().attemptState());assertEquals(item.progress().attemptId(),next.progress().attemptId());
        assertEquals(landing(42),next.progress().execution().landing());assertEquals(item.generation(),next.generation());
    }
    @Test void aLandingOfAnotherPullRequestCannotCompleteTheItem(){
        assertThrows(IllegalArgumentException.class,()->WorkItemLifecycle.landed(atLand("approve",1),landing(43)));
    }
    @Test void landHandedWaitsAtLandForTheOperator(){
        var waiting=atLand("approve",1);
        var gated=WorkItemLifecycle.enter(waiting.decision(1,waiting.authority(),waiting.policy(),"land","awaiting_input","phase_completed","PHASE_COMPLETED",null,waiting.progress().reserve(false)),
                waiting,4,false,Instant.EPOCH,true,UUID.randomUUID());
        assertNotNull(gated.gate());
        var approved=WorkItemLifecycle.state(gated,"active","phase_started","PHASE_STARTED",gated.gate().resolve("APPROVED","TEST-operator","TEST-key",null),gated.progress());
        var next=WorkItemLifecycle.landHanded(approved,"land_blocked");
        assertEquals("land",next.phase());assertEquals("awaiting_input",next.workflowStatus());assertEquals("land_blocked",next.reason());
        assertEquals("LAND_HANDED",next.milestone());assertNull(next.gate(),"an approval resolved before the hand-off is never reused");
        assertFalse(next.progress().reserved());assertEquals(approved.progress().execution(),next.progress().execution());
    }
    @Test void everyHandOffReasonWaitsAtLand(){
        assertEquals(Set.of("land_head_moved","land_checks_timeout","land_checks_not_code","land_blocked","land_pr_draft","land_merge_refused",
                "land_merge_method_not_allowed","land_fix_attempts_exhausted","land_item_limit_reached","land_fix_review_blocked",
                "land_fix_run_failed","land_fix_stopped","land_account_unavailable","land_read_failed","land_policy_changed"),WorkItemLifecycle.LAND_HANDOFF_REASONS);
        for(String reason:WorkItemLifecycle.LAND_HANDOFF_REASONS)assertEquals(reason,WorkItemLifecycle.landHanded(atLand("approve",1),reason).reason());
    }
    // Retry land (§7.6, A3): a fresh gate on the head that was verified and reviewed, never an earlier approval.
    @Test void retryLandOpensAGateOnTheVerifiedHead(){
        var handed=WorkItemLifecycle.landHanded(atLand("approve",1),"land_blocked");UUID decision=UUID.randomUUID();
        var next=WorkItemLifecycle.retryLandGate(handed,handed,new WorkItemLifecycle.GateOpening(7,Instant.EPOCH,decision));
        assertEquals("land",next.phase());assertEquals("waiting_approval",next.workflowStatus());assertEquals("approval_required",next.reason());
        assertEquals("LAND_RETRY_REQUESTED",next.milestone());
        assertEquals(decision,next.gate().id());assertEquals("OPEN",next.gate().state());assertEquals("land",next.gate().phase());
        assertEquals(handed.progress().execution().head(),next.gate().artifact());
        assertEquals(8,next.gate().itemRevision());assertEquals(handed.policyRevision(),next.gate().policyRevision());assertEquals(handed.generation(),next.gate().generation());
        assertTrue(next.progress().reserved());assertEquals(handed.progress().execution(),next.progress().execution());
    }
    @Test void retryLandFollowsOnlyAHandOff(){
        assertThrows(IllegalStateException.class,()->WorkItemLifecycle.retryLandGate(atLand("approve",1),null,new WorkItemLifecycle.GateOpening(3,Instant.EPOCH,UUID.randomUUID())));
        var stopped=WorkItemLifecycle.pullRequestClosed(atLand("approve",1));
        assertThrows(IllegalStateException.class,()->WorkItemLifecycle.retryLandGate(stopped,null,new WorkItemLifecycle.GateOpening(3,Instant.EPOCH,UUID.randomUUID())));
    }
    // Stop (§7.6): the handed item ends; the pull request stays as it is, so its execution is kept.
    @Test void landStoppedEndsAHandedItem(){
        var handed=WorkItemLifecycle.landHanded(atLand("approve",1),"land_blocked");
        var next=WorkItemLifecycle.landStopped(handed);
        assertEquals("land",next.phase());assertEquals("stopped",next.workflowStatus());assertEquals("land_stopped_by_operator",next.reason());
        assertEquals("LAND_STOPPED",next.milestone());assertNull(next.gate());assertFalse(next.progress().reserved());
        assertEquals(handed.progress().execution(),next.progress().execution());
    }
    @Test void aLateMergeRecordsItsCommitWithoutReplacingTheStop() {
        var stopped = WorkItemLifecycle.stopActiveLand(atLand("approve", 1));
        var observed = WorkItemLifecycle.landed(stopped, landing(42));
        assertEquals("stopped", observed.workflowStatus());
        assertEquals(stopped.reason(), observed.reason());
        assertTrue(WorkItemLifecycle.landedIn(List.of(stopped, observed), 1, 42));
        assertFalse(observed.progress().reserved());
    }

    @Test void stopAtTheLandGateWithdrawsApproval() {
        var stopped = WorkItemStop.land(atLandGate());
        assertEquals("SUPERSEDED", stopped.gate().state());
        assertEquals("LAND_STOPPED", stopped.milestone());
        assertTrue(WorkItemStop.byOperator(stopped));
    }

    @Test void stopActiveLandEndsAnActiveLand(){
        WorkItemEvent item=atLand("approve",1);
        WorkItemEvent next=WorkItemLifecycle.stopActiveLand(item);
        assertEquals("land",next.phase());assertEquals("stopped",next.workflowStatus());assertEquals("land_stopped_by_operator",next.reason());
        assertEquals("LAND_STOPPED",next.milestone());assertEquals("completed",next.progress().attemptState());assertFalse(next.progress().reserved());
        assertEquals(item.progress().execution(),next.progress().execution());
        assertThrows(IllegalStateException.class,()->WorkItemLifecycle.stopActiveLand(WorkItemLifecycle.landHanded(item,"land_blocked")));
    }
    @Test void landStoppedFollowsOnlyAHandOff(){
        assertThrows(IllegalStateException.class,()->WorkItemLifecycle.landStopped(atLand("approve",1)));
    }
    // Review of slice 9: land unavailable on this forge or for this repository, or switched off, leaves the delivered pull
    // request open with no other way on, so Stop ends it there too. Retry land still follows only a hand-off.
    @Test void landStoppedEndsAnItemWhoseLandIsUnavailableOrOff(){
        WorkItemEvent land=atLand("approve",1);
        for(List<String> waiting:List.of(List.of("capability_unavailable","land_capability_unavailable","CAPABILITY_UNAVAILABLE"),
                List.of("not_eligible","land_off","WORK_ITEM_REFUSED"))) {
            WorkItemEvent item=WorkItemLifecycle.state(land,waiting.get(0),waiting.get(1),waiting.get(2),null,land.progress().reserve(false));
            WorkItemEvent next=WorkItemLifecycle.landStopped(item);
            assertEquals("stopped",next.workflowStatus());assertEquals("land_stopped_by_operator",next.reason());assertEquals("LAND_STOPPED",next.milestone());
            assertEquals(item.progress().execution(),next.progress().execution());
            assertThrows(IllegalStateException.class,()->WorkItemLifecycle.retryLandGate(item,null,new WorkItemLifecycle.GateOpening(3,Instant.EPOCH,UUID.randomUUID())));
        }
    }
    @Test void anUnknownHandOffReasonIsRefused(){
        assertThrows(IllegalArgumentException.class,()->WorkItemLifecycle.landHanded(atLand("approve",1),"TEST-x"));
    }
    @Test void aClosedPullRequestStopsTheItem(){
        var item=atLand("approve",1);var next=WorkItemLifecycle.pullRequestClosed(item);
        assertEquals("stopped",next.workflowStatus());assertEquals("pr_closed_by_human",next.reason());assertEquals("PULL_REQUEST_CLOSED",next.milestone());
        assertEquals("land",next.phase());assertFalse(next.progress().reserved());assertNull(next.progress().execution().landing());
    }
    WorkItemEvent atLandGate(){
        var waiting=atLand("approve",1);
        var gated=WorkItemLifecycle.enter(waiting.decision(1,waiting.authority(),waiting.policy(),"land","awaiting_input","phase_completed","PHASE_COMPLETED",null,waiting.progress().reserve(false)),
                waiting,4,false,Instant.EPOCH,true,UUID.randomUUID());
        assertEquals("OPEN",gated.gate().state());
        return gated;
    }
    /** A delivered item running another phase when the merge is seen: a fix build (§7.8) or a verify. */
    WorkItemEvent activeIn(String phase){
        var item=atLand("approve",1);
        var progress=WorkProgress.empty().start(UUID.randomUUID(),phase,Instant.EPOCH).withExecution(item.progress().execution());
        return item.decision(1,item.authority(),item.policy(),phase,"active","phase_started","PHASE_STARTED",null,progress);
    }
    // An open gate left on a terminal item would be expired later and turn the merged item into stopped/gate_expired.
    @Test void landedSupersedesAnOpenGate(){
        var gated=atLandGate();var next=WorkItemLifecycle.landed(gated,landing(42));
        assertEquals("SUPERSEDED",next.gate().state());assertEquals(gated.gate().id(),next.gate().id());
        assertEquals(gated.gate().version()+1,next.gate().version());
    }
    @Test void aClosedPullRequestSupersedesAnOpenGate(){
        var gated=atLandGate();var next=WorkItemLifecycle.pullRequestClosed(gated);
        assertEquals("SUPERSEDED",next.gate().state());assertEquals(gated.gate().id(),next.gate().id());
    }
    @Test void aResolvedGateIsCarriedUnchanged(){
        var gated=atLandGate();var approved=WorkItemLifecycle.state(gated,"active","phase_started","PHASE_STARTED",gated.gate().resolve("APPROVED","TEST-operator","TEST-key",null),gated.progress());
        assertEquals(approved.gate(),WorkItemLifecycle.landed(approved,landing(42)).gate());
        assertEquals(approved.gate(),WorkItemLifecycle.pullRequestClosed(approved).gate());
    }
    // The run of another phase is still out; its late result must reach recordLateBuild, never result_already_applied.
    @Test void landedLeavesAnotherPhasesAttemptOpenForItsLateResult(){
        for(String phase:List.of("build","verify")) {
            var item=activeIn(phase);var next=WorkItemLifecycle.landed(item,landing(42));
            assertEquals("started",next.progress().attemptState(),phase);assertFalse(next.progress().reserved(),phase);
            assertEquals(item.progress().attemptId(),next.progress().attemptId(),phase);assertEquals("completed",next.workflowStatus(),phase);
        }
    }
    @Test void landedInSeesOnlyThisGenerationAndPullRequest(){
        var item=atLand("approve",1);var landed=WorkItemLifecycle.landed(item,landing(42));
        var history=List.of(item,landed);
        assertTrue(WorkItemLifecycle.landedIn(history,1,42));
        assertFalse(WorkItemLifecycle.landedIn(history,2,42),"a landing of an earlier generation is not this one's");
        assertFalse(WorkItemLifecycle.landedIn(history,1,43),"a landing of another pull request is not this one's");
        assertFalse(WorkItemLifecycle.landedIn(List.of(item),1,42));
        // A later fact that is not the landing itself must not hide it.
        assertTrue(WorkItemLifecycle.landedIn(List.of(item,landed,landed.withMilestone("POLICY_OBSERVED")),1,42));
    }
}
