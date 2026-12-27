package dev.codespire.contract.work;

import org.junit.jupiter.api.Test;
import java.time.Instant;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkProgressTest {
    WorkPolicyLimits limits=new WorkPolicyLimits(60,5,20,7200,2_000_000,40,Set.of());
    WorkProgress usage(long runs,long steps,long wall,long cost,long calls) {return new WorkProgress(UUID.randomUUID(),"build","completed",false,Instant.EPOCH,runs,steps,wall,cost,calls);}
    @Test void replacingABuildKeepsTheSpendAndCursor() {
        var interrupted = repaired(1, 1, 2).start(UUID.randomUUID(), "build", Instant.EPOCH);
        var retired = interrupted.supersedeBuild();
        assertEquals("superseded", retired.attemptState());
        assertFalse(retired.reserved());
        assertEquals(interrupted.attemptId(), retired.attemptId());
        var retry = retired.start(UUID.randomUUID(), "build", Instant.EPOCH);
        assertEquals(3, retry.runs());
        assertEquals(2, retry.repairs());
        assertEquals(1, retry.steps());
        assertEquals(4, retry.costMillicents());
    }
    @Test void restartFencesReviewAndLandWithoutAnotherCharge() {
        for (String phase : List.of("review", "land")) {
            var active = usage(2, 2, 3, 4, 5).start(UUID.randomUUID(), phase, Instant.EPOCH);
            assertSame(active, active.supersedeBuild());
            var stopped = active.supersedeAttempt();
            assertEquals("superseded", stopped.attemptState());
            assertEquals(2, stopped.runs());
            assertFalse(stopped.reserved());
            assertSame(stopped, stopped.supersedeAttempt());
        }
    }
    @Test void runCapStopsBuild(){assertFalse(usage(5,0,0,0,0).within(limits,"build"));}
    @Test void stepCapStopsBuild(){assertFalse(usage(0,20,0,0,0).within(limits,"build"));}
    @Test void wallCapStopsTheNextPhase(){assertFalse(usage(0,0,7200,0,0).within(limits,"plan"));}
    @Test void costCapStopsTheNextPhase(){assertFalse(usage(0,0,0,2_000_000,0).within(limits,"plan"));}
    @Test void callCapStopsTheNextPhase(){assertFalse(usage(0,0,0,0,40).within(limits,"plan"));}
    @Test void legacyProfilesCannotStartExecution(){assertFalse(WorkProgress.empty().within(WorkPolicyLimits.inactive(),"build"));assertEquals(0,WorkPolicyLimits.inactive().maxRunsPerItem());}
    // A plan step is counted when it completes, not when its build starts (M4 slice 3, A11): a retried step counts once.
    @Test void startingABuildConsumesItsRunButNoStep(){var progress=usage(1,2,3,4,5).start(UUID.randomUUID(),"build",Instant.EPOCH);assertEquals(2,progress.runs());assertEquals(2,progress.steps());assertEquals(0,progress.repairs(),"a build of the plan is no repair");assertTrue(progress.reserved());}
    @Test void stepsCountCompletionsNotStarts(){
        var started=usage(1,2,3,4,5).start(UUID.randomUUID(),"build",Instant.EPOCH);
        assertEquals(2,started.steps(),"a start counts no step");
        assertEquals(3,started.completeStep().steps(),"a completion counts one");
    }
    @Test void draftRunsDoNotCountTowardMaxRuns(){
        var spec=usage(5,0,0,0,0).start(UUID.randomUUID(),"spec",Instant.EPOCH);
        assertEquals(5,spec.runs());assertEquals(5,spec.start(UUID.randomUUID(),"plan",Instant.EPOCH).runs());
    }
    WorkProgress repaired(long runs,long steps,long repairs) {return new WorkProgress(UUID.randomUUID(),"build","completed",false,Instant.EPOCH,runs,steps,3,4,5,false,null,repairs);}
    // A repair after a plan that used every step or every build is no plan step (A11, decision 12) and no build of the plan (artyomsv/code-spire#767).
    @Test void aRepairIsRefusedByItsOwnCountAndNotByThePlan(){
        assertFalse(repaired(1,20,0).within(limits,"build"),"a plan step past the limit is refused");
        assertNull(repaired(1,20,0).repairLimitReached(limits,15),"a repair is no plan step");
        assertNull(repaired(5,0,14).repairLimitReached(limits,15),"a repair is no build of the plan");
        assertEquals("maxRepairsPerItem",repaired(0,0,15).repairLimitReached(limits,15));
        assertNull(repaired(0,0,15).repairLimitReached(limits,16));
    }
    @Test void usedUpRepairsDoNotStopThePlan(){assertNull(repaired(4,19,15).limitReached(limits,"build"));}
    @Test void everyCopyKeepsBothCounts(){
        WorkProgress progress=repaired(2,1,7);
        UUID id=UUID.randomUUID();
        Map<String,WorkProgress> copies=Map.of("reserve",progress.reserve(true),"unknownUsage",progress.unknownUsage(),"withExecution",progress.withExecution(null),
                "start",progress.start(id,"verify",Instant.EPOCH),"startKeepingExecution",progress.startKeepingExecution(id,"verify",Instant.EPOCH),
                "finish",progress.finish(1,1,1),"account",progress.account(1,1,1),"completeStep",progress.completeStep(),"withSteps",progress.withSteps(0));
        copies.forEach((name,copy)->{assertEquals(7,copy.repairs(),name);assertEquals(2,copy.runs(),name);});
        assertEquals(7,progress.start(id,"build",Instant.EPOCH).repairs(),"a build of the plan keeps the repairs");
    }
    static WorkExecution execution() {return new WorkExecution("TEST-run",new WorkRunBinding("TEST-item",1,UUID.randomUUID(),"a".repeat(64)),"b".repeat(40),null,null,null);}
    @Test void onlyTheUsageStaysForAResumedItem(){
        WorkProgress used=new WorkProgress(UUID.randomUUID(),"build","started",true,Instant.EPOCH,2,1,3,4,5,true,execution(),7);
        assertEquals(new WorkProgress(null,null,null,false,null,2,1,3,4,5,true,null,7),used.usageOnly());
    }
    @Test void progressMadeWithoutRepairsHasNone(){
        WorkExecution execution=execution();
        WorkProgress progress=new WorkProgress(UUID.randomUUID(),"build","started",true,Instant.EPOCH,2,1,3,4,5,true,execution);
        assertEquals(0,progress.repairs());assertEquals(execution,progress.execution());assertTrue(progress.usageUnknown());
    }
    @Test void readmissionCanResetTheStepCount(){assertEquals(0,usage(1,2,3,4,5).withSteps(0).steps());}
    @Test void otherPhasesDoNotConsumeBuildAttempts(){var progress=usage(1,2,3,4,5).start(UUID.randomUUID(),"spec",Instant.EPOCH);assertEquals(1,progress.runs());assertEquals(2,progress.steps());}
    @Test void resultUsageAccumulatesWithoutResettingAttempts(){var progress=usage(1,2,3,4,5).finish(10,20,30);assertEquals(13,progress.wallSeconds());assertEquals(24,progress.costMillicents());assertEquals(35,progress.calls());assertEquals(1,progress.runs());assertFalse(progress.reserved());}
    @Test void negativeWallIsRejected(){assertThrows(IllegalArgumentException.class,()->WorkProgress.empty().finish(-1,0,0));}
    @Test void negativeCostIsRejected(){assertThrows(IllegalArgumentException.class,()->WorkProgress.empty().finish(0,-1,0));}
    @Test void negativeCallsAreRejected(){assertThrows(IllegalArgumentException.class,()->WorkProgress.empty().finish(0,0,-1));}
    // A land fix builds on the pull request it fixes (M4 land, spec §7.5): the build is counted as a repair and the execution kept.
    @Test void startKeepingExecutionCountsARepair(){
        WorkExecution execution=execution();
        WorkProgress progress=usage(1,2,3,4,5).withExecution(execution).startKeepingExecution(UUID.randomUUID(),"build",Instant.EPOCH);
        assertEquals(1,progress.repairs());assertEquals(1,progress.runs(),"a fix is no build of the plan");assertEquals(2,progress.steps(),"a fix is not a plan step");assertTrue(progress.reserved());
        assertEquals("started",progress.attemptState());assertEquals(execution,progress.execution());
    }
    // A specification or plan run counts toward wall clock, cost and calls, never toward runs or steps (A11).
    @Test void draftPhasesDoNotCountRunsOrSteps(){
        for(String phase:List.of("spec","plan")){var progress=usage(1,2,3,4,5).start(UUID.randomUUID(),phase,Instant.EPOCH);assertEquals(1,progress.runs(),phase);assertEquals(2,progress.steps(),phase);}
    }
    @Test void belowAllCapsCanProceed(){assertTrue(usage(4,19,7199,1_999_999,39).within(limits,"build"));}
    // A plan may have no more steps than the step limit, the cursor holds, or the runs left buy (M4 slice 3, A8, A11).
    @Test void thePlanStepBoundIsTheLeastOfItsThreeLimits(){
        assertEquals(5,usage(0,0,0,0,0).planStepBound(limits),"5 runs bound 20 steps");
        assertEquals(1,usage(4,0,0,0,0).planStepBound(limits));
        assertEquals(0,usage(6,0,0,0,0).planStepBound(limits),"never negative");
        assertEquals(WorkSteps.MAX_STEPS,usage(0,0,0,0,0).planStepBound(new WorkPolicyLimits(60,500,100,7200,2_000_000,40,Set.of())));
        assertEquals(20,usage(0,0,0,0,0).planStepBound(new WorkPolicyLimits(60,500,20,7200,2_000_000,40,Set.of())));
    }
}
