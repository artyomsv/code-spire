package dev.codespire.contract.work;

import dev.codespire.worksource.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkPolicyBoundsTest {
    @Test void gateLifetimeCannotOverflowTheStoredDeadline(){assertThrows(IllegalArgumentException.class,()->new WorkPolicyLimits(Long.MAX_VALUE,1,1,1,1,1,Set.of()));}
    WorkPolicyLimits limits(long calls,String path){return new WorkPolicyLimits(60,5,20,7200,2_000_000,calls,Set.of(path));}
    WorkPolicy.Profile profile(int order,long calls,String path){return new WorkPolicy.Profile(UUID.randomUUID(),"TEST-profile-"+order,1,order,Map.of(WorkPolicy.Phase.INTAKE,"auto"),limits(calls,path));}
    CurrentLabel label(String name){return new CurrentLabel(name,"900123",LabelEvent.Origin.AUDIT_TRAIL,"TEST-event",CurrentLabel.Reason.ATTRIBUTED);}
    @Test void everyEligibleLabelRestrictsNumericCaps(){
        var selected=profile(1,40,"TEST-selected/**");var other=profile(2,3,"TEST-other/**");var ceiling=profile(3,100,"TEST-ceiling/**");
        var result=WorkPolicy.select(List.of(label("TEST-first"),label("TEST-other")),Set.of("900123"),Map.of("TEST-first",selected,"TEST-other",other),ceiling,null,null);
        assertEquals(selected,result.selected());assertEquals(3,result.limits().maxCallsPerItem());assertEquals("policy_clamped",result.reason());
    }
    @Test void admittedCapsCannotBeWidenedByNewLabelsOrCeilings(){
        var selected=profile(1,40,"TEST-selected/**");
        var result=WorkPolicy.select(List.of(label("TEST-first")),Set.of("900123"),Map.of("TEST-first",selected),selected,null,limits(2,"TEST-admitted/**"));
        assertEquals(2,result.limits().maxCallsPerItem());assertEquals("policy_clamped",result.reason());
    }
    @Test void allAppliedProtectedPathsAccumulate(){
        var selected=profile(1,40,"TEST-selected/**");var other=profile(2,40,"TEST-other/**");var ceiling=profile(3,40,"TEST-ceiling/**");
        var result=WorkPolicy.select(List.of(label("TEST-first"),label("TEST-other")),Set.of("900123"),Map.of("TEST-first",selected,"TEST-other",other),ceiling,null,limits(40,"TEST-admitted/**"));
        assertEquals(Set.of("TEST-selected/**","TEST-other/**","TEST-ceiling/**","TEST-admitted/**"),result.limits().protectedPaths());
    }
    @Test void aNumericOnlyRestrictionMustSayItWasClamped(){
        var selected=profile(1,40,"TEST-common/**");var ceiling=profile(2,2,"TEST-common/**");
        var result=WorkPolicy.select(List.of(label("TEST-first")),Set.of("900123"),Map.of("TEST-first",selected),ceiling,null,null);
        assertEquals(selected.modes(),result.effective());assertEquals("policy_clamped",result.reason());
    }
    WorkPolicyLimits runs(long runs){return new WorkPolicyLimits(60,runs,20,7200,2_000_000,40,Set.of("TEST-common/**"));}
    WorkPolicy.Profile allowing(int order,long runs){return new WorkPolicy.Profile(UUID.randomUUID(),"TEST-profile-"+order,1,order,Map.of(WorkPolicy.Phase.INTAKE,"auto"),runs(runs));}
    /** An item admitted with 15 runs under a profile of 15, granted 5 more, read under {@code ceiling}. */
    WorkPolicy.Selection granted(WorkPolicy.Profile selected,WorkPolicy.Profile ceiling){
        return granted(selected,ceiling,new WorkPolicy.Admission(null,runs(15),5));
    }
    WorkPolicy.Selection granted(WorkPolicy.Profile selected,WorkPolicy.Profile ceiling,WorkPolicy.Admission admission){
        return WorkPolicy.select(List.of(label("TEST-first")),new WorkPolicy.Rules(Set.of("900123"),Map.of("TEST-first",selected),ceiling),admission);
    }
    @Test void aGrantGoesOverTheProfileAndTheCeiling(){
        WorkPolicy.Selection result=granted(allowing(1,15),allowing(2,15));
        assertEquals(runs(20),result.limits(),"only the runs change");
        assertEquals(5,result.extraRuns());assertEquals(runs(15),result.baseLimits());
    }
    @Test void aLowerCeilingStillLowersAGrantedItem(){
        WorkPolicy.Selection result=granted(allowing(1,15),allowing(2,10));
        assertEquals(15,result.limits().maxRunsPerItem());assertEquals(10,result.baseLimits().maxRunsPerItem());
        assertEquals("policy_clamped",result.reason());
    }
    @Test void aZeroMaximumStopsAGrantedItem(){
        WorkPolicy.Selection result=granted(allowing(1,15),allowing(2,0));
        assertEquals(0,result.limits().maxRunsPerItem());assertEquals(0,result.baseLimits().maxRunsPerItem());
    }
    @Test void aGrantThatDoesNotFitStopsAtTheLargestNumber(){
        long most=Long.MAX_VALUE-3;
        WorkPolicy.Selection result=granted(allowing(1,most),allowing(2,most),new WorkPolicy.Admission(null,runs(most),5));
        assertEquals(Long.MAX_VALUE,result.limits().maxRunsPerItem());assertEquals(3,result.extraRuns(),"only what fits is granted");
        assertEquals(runs(most),result.baseLimits(),"the base stays exact");
        assertEquals(result,result.withExtraRuns(5),"the same grant again changes nothing");
    }
    @Test void theLargestGrantOnTheLargestLimitDoesNotOverflow(){
        WorkPolicy.Selection result=granted(allowing(1,Long.MAX_VALUE),allowing(2,Long.MAX_VALUE),new WorkPolicy.Admission(null,null,Long.MAX_VALUE));
        assertEquals(runs(Long.MAX_VALUE),result.limits());assertEquals(runs(Long.MAX_VALUE),result.baseLimits());
        assertEquals(runs(15),granted(allowing(1,15),allowing(2,15),new WorkPolicy.Admission(null,null,Long.MAX_VALUE)).baseLimits());
    }
    @Test void aGrantAloneIsNotAClamp(){
        assertEquals("policy_selected",granted(allowing(1,15),allowing(2,15)).reason());
    }
    @Test void thePinTakesTheLargerNumberAndKeepsItsPaths(){
        WorkPolicyLimits pin=new WorkPolicyLimits(15,15,15,15,15,15,Set.of("TEST-pinned/**"));
        assertEquals(pin,pin.atLeast(new WorkPolicyLimits(10,10,10,10,10,10,Set.of("TEST-other/**"))));
        assertEquals(new WorkPolicyLimits(30,31,32,33,34,35,Set.of("TEST-pinned/**")),
                pin.atLeast(new WorkPolicyLimits(30,31,32,33,34,35,Set.of("TEST-other/**"))));
    }
}
