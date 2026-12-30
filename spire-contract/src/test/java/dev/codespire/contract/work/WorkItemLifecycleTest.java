package dev.codespire.contract.work;

import dev.codespire.worksource.*;
import org.junit.jupiter.api.Test;
import java.net.URI;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkItemLifecycleTest {
    @Test void externalClosurePreservesAnUnstartedDraftAcrossPolicyChanges() {
        var waiting = decide(profile(Map.of(WorkPolicy.Phase.INTAKE,"auto",WorkPolicy.Phase.SPEC,"auto")))
                .drafted(WorkDraft.admitted());
        var done = WorkExternalClosure.decide(List.of(waiting)).orElseThrow();
        assertFalse(WorkExternalClosure.completed(waiting));
        assertTrue(WorkExternalClosure.completed(done));
        assertEquals(waiting.draft(), done.draft());
        assertEquals(waiting.phase(), done.phase());
        assertNull(done.progress().attemptId());
        var removed = decide(profile(Map.of(WorkPolicy.Phase.INTAKE,"off")));
        assertSame(done, WorkItemLifecycle.reconcile("TEST-item", source, repository, issue, 2, authority(), removed.policy(), done));
        assertTrue(WorkExternalClosure.decide(List.of(done, waiting)).isEmpty());
        assertTrue(WorkExternalClosure.decide(List.of()).isEmpty());
    }

    @Test void externalClosureEndsBothKindsOfRepair() {
        var review = new WorkReviewFixDecisionTest().atReview("auto");
        var repair = WorkReviewFixLifecycle.requested(review);
        var done = WorkExternalClosure.decide(List.of(repair)).orElseThrow();
        assertTrue(WorkReviewFixLifecycle.holdsPullRequest(List.of(repair)));
        assertFalse(WorkReviewFixLifecycle.holdsPullRequest(List.of(repair, done)));
        var land = repair.withMilestone("LAND_FIX_REQUESTED");
        assertTrue(WorkItemLifecycle.landFixInProgress(List.of(land)));
        assertFalse(WorkItemLifecycle.landFixInProgress(List.of(land, done)));
    }

    @Test void externalClosureKeepsTheStoppedReviewAndCannotReplaceALanding() {
        var review = new WorkReviewFixDecisionTest().atReview("auto");
        var stopped = WorkItemLifecycle.state(review, "stopped", "gate_expired", "WORK_ITEM_REFUSED",
                null, review.progress().usageOnly());
        var closed = WorkItemLifecycle.pullRequestClosed(review);
        var done = WorkExternalClosure.decide(List.of(review, closed)).orElseThrow();
        assertEquals(closed.progress(), done.progress());
        assertEquals("review", done.phase());
        assertTrue(WorkExternalClosure.decide(List.of(review, stopped)).isPresent());
        var landing = new WorkLanding(review.progress().execution().pullRequest(), "c".repeat(40),
                "merge", WorkLanding.FACTORY, java.time.Instant.EPOCH);
        var landed = WorkItemLifecycle.landed(review, landing);
        assertTrue(WorkExternalClosure.decide(List.of(review, landed, stopped)).isEmpty());
    }

    @Test void recordedControlSurvivesPersistedEventRoundTrip()throws Exception {
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
        var item=decide(profile(Map.of(WorkPolicy.Phase.INTAKE,"auto",WorkPolicy.Phase.SPEC,"auto")))
                .controlled(new WorkControl("TEST-run",new WorkRunBinding("TEST-item",1,UUID.randomUUID(),"a".repeat(64)),
                        "TEST-branch","900001","900002","TEST-operator","TEST-reviewed changes","b".repeat(40),"TEST-tracker-id").withBuildStart(1, "TEST-prior"));
        assertEquals(item,mapper.readValue(mapper.writeValueAsBytes(item),WorkItemEvent.class));
    }
    @Test void olderEventWithoutControlStillReplays()throws Exception {
        var mapper=new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules();
        var item=decide(profile(Map.of(WorkPolicy.Phase.INTAKE,"auto",WorkPolicy.Phase.SPEC,"auto")));
        var json=(com.fasterxml.jackson.databind.node.ObjectNode)mapper.valueToTree(item);json.remove("control");
        assertEquals(item,mapper.treeToValue(json,WorkItemEvent.class));
    }
    @Test void policyObservationPreservesTheRecordedTrackerIdentityBeforeAnyPhaseStarts() {
        var previous=decide(profile(Map.of(WorkPolicy.Phase.INTAKE,"auto",WorkPolicy.Phase.SPEC,"auto")))
                .controlled(new WorkControl(null,null,null,null,null,null,null,null,"TEST-stable-tracker-id"));
        var next=WorkItemLifecycle.reconcile("TEST-item",source,repository,issue,2,authority(),previous.policy(),previous);
        assertEquals(previous.control(),next.control());
    }
    WorkItemEvent.Authority authority(){return new WorkItemEvent.Authority(UUID.randomUUID(),1,1,1);}
    final UUID source=UUID.randomUUID(),repository=UUID.randomUUID();
    final WorkIssueLocation issue=new WorkIssueLocation(new WorkIssueRef(WorkSourceType.GITHUB,"https://tracker.example.test","TEST-project","TEST-issue"),"TEST-42",URI.create("https://tracker.example.test/TEST-42"));
    WorkPolicy.Profile profile(Map<WorkPolicy.Phase,String> modes){return new WorkPolicy.Profile(UUID.randomUUID(),"TEST-profile",1,0,modes);}
    WorkItemEvent decide(WorkPolicy.Profile profile){return WorkItemLifecycle.reconcile("TEST-item",source,repository,issue,1,authority(),
            new WorkPolicy.Selection(profile,profile.modes(),List.of(),"policy_selected",List.of(),profile),null);}
    private static final long REPAIRS=WorkProgress.REPAIRS_PER_ITEM;
    /** Counts of a delivered item, for each of the two fixes: its fixtures allow 5 builds of the plan. */
    private static WorkItemEvent delivered(WorkItemLifecycle.EntryMode fix,long repairs) {
        WorkItemEvent item=fix==WorkItemLifecycle.EntryMode.LAND_FIX?new WorkLandFixDecisionTest().atLand("auto"):new WorkReviewFixDecisionTest().atReview("auto");
        return WorkItemRepairsTest.counted(item,5,0,repairs);
    }
    private static WorkItemEvent entering(WorkItemEvent item,String phase,WorkItemLifecycle.EntryMode mode) {
        WorkReviewFixDecisionTest fixture=new WorkReviewFixDecisionTest();
        return fixture.enter(fixture.before(item,phase),mode);
    }
    private static final List<WorkItemLifecycle.EntryMode> FIXES=List.of(WorkItemLifecycle.EntryMode.REVIEW_FIX,WorkItemLifecycle.EntryMode.LAND_FIX);
    /** The builds of the plan and the repairs have a count each (artyomsv/code-spire#767). */
    @Test void aFixBuildsWhenThePlanUsedAllItsBuilds() {
        for(WorkItemLifecycle.EntryMode fix:FIXES) {
            WorkItemEvent item=delivered(fix,REPAIRS-1);
            WorkItemEvent fixing=entering(item,"build",fix);
            assertEquals("active",fixing.workflowStatus(),fix.name());assertEquals("phase_started",fixing.reason(),fix.name());
            assertEquals(REPAIRS,fixing.progress().repairs(),fix.name());assertEquals(5,fixing.progress().runs(),fix.name());
            assertEquals("policy_cap_reached",entering(item,"build",WorkItemLifecycle.EntryMode.ORDINARY).reason(),"a build of the plan is refused");
        }
    }
    @Test void theSixteenthRepairIsRefused() {
        for(WorkItemLifecycle.EntryMode fix:FIXES) {
            WorkItemEvent refused=entering(delivered(fix,REPAIRS),"build",fix);
            assertEquals("stopped",refused.workflowStatus(),fix.name());assertEquals("policy_cap_reached",refused.reason(),fix.name());
            assertEquals(REPAIRS,refused.progress().repairs(),fix.name());
        }
    }
    /** The last repair used the count up, and it must still be checked, pushed and reviewed. */
    @Test void theLastRepairStillPassesTheLaterPhases() {
        for(WorkItemLifecycle.EntryMode fix:FIXES)for(String phase:List.of("verify","deliver","review")) {
            WorkItemEvent next=entering(delivered(fix,REPAIRS),phase,fix);
            assertEquals("active",next.workflowStatus(),fix+" "+phase);assertEquals(phase,next.progress().attemptPhase());
            assertEquals(REPAIRS,next.progress().repairs(),fix+" "+phase);
        }
    }
    @Test void offIntakeCannotAdvance(){WorkItemEvent item=decide(profile(Map.of(WorkPolicy.Phase.INTAKE,"off",WorkPolicy.Phase.SPEC,"auto")));assertEquals("not_eligible",item.workflowStatus());assertEquals("intake_off",item.reason());assertEquals("intake",item.phase());}
    @Test void approveIntakeCannotAdvanceWithoutAnApprovalCapability(){WorkItemEvent item=decide(profile(Map.of(WorkPolicy.Phase.INTAKE,"approve",WorkPolicy.Phase.SPEC,"auto")));assertEquals("capability_unavailable",item.workflowStatus());assertEquals("intake_approval_unavailable",item.reason());}
    @Test void policyRedeliveryCannotRestartAnOperatorStopBeforePreparation() {
        var waiting = decide(profile(Map.of(WorkPolicy.Phase.INTAKE,"auto",WorkPolicy.Phase.SPEC,"auto")));
        var stopped = WorkItemStop.ordinary(waiting);
        var next = WorkItemLifecycle.reconcile("TEST-item",source,repository,issue,2,authority(),waiting.policy(),stopped);
        assertEquals("stopped", next.workflowStatus());
        assertEquals(stopped.reason(), next.reason());
    }
    @Test void offSpecificationStopsTheItem(){WorkItemEvent item=decide(profile(Map.of(WorkPolicy.Phase.INTAKE,"auto",WorkPolicy.Phase.SPEC,"off")));assertEquals("stopped",item.workflowStatus());assertEquals("spec_off",item.reason());}
    @Test void omittedSpecificationStopsTheItem(){assertEquals("stopped",decide(profile(Map.of(WorkPolicy.Phase.INTAKE,"auto"))).workflowStatus());}
    @Test void approveSpecificationCannotPretendToHaveAGate(){WorkItemEvent item=decide(profile(Map.of(WorkPolicy.Phase.INTAKE,"auto",WorkPolicy.Phase.SPEC,"approve")));assertEquals("capability_unavailable",item.workflowStatus());assertEquals("spec_approval_unavailable",item.reason());}
    @Test void autoSpecificationWaitsForRealInput(){WorkItemEvent item=decide(profile(Map.of(WorkPolicy.Phase.INTAKE,"auto",WorkPolicy.Phase.SPEC,"auto")));assertEquals("awaiting_input",item.workflowStatus());assertEquals("specification_required",item.reason());assertEquals("spec",item.phase());assertEquals(1,item.generation());}
    @Test void anAbsentSelectionCannotUseAModeVector(){WorkItemEvent item=WorkItemLifecycle.reconcile("TEST-item",source,repository,issue,1,authority(),new WorkPolicy.Selection(null,Map.of(WorkPolicy.Phase.INTAKE,"auto",WorkPolicy.Phase.SPEC,"auto"),List.of(),"no_eligible_label",List.of(),null),null);assertEquals("not_eligible",item.workflowStatus());}
    @Test void laterSelectionsCannotReplaceTheAdmissionPin(){WorkItemEvent previous=decide(profile(Map.of(WorkPolicy.Phase.INTAKE,"auto",WorkPolicy.Phase.SPEC,"auto")));WorkPolicy.Profile edited=profile(Map.of(WorkPolicy.Phase.INTAKE,"auto",WorkPolicy.Phase.SPEC,"auto"));WorkItemEvent next=WorkItemLifecycle.reconcile("TEST-item",source,repository,issue,2,authority(),new WorkPolicy.Selection(edited,edited.modes(),List.of(),"policy_selected",List.of(),edited),previous);assertEquals(previous.admittedProfile(),next.admittedProfile());assertEquals(previous.generation(),next.generation());}
}
